package app.rho.platform

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.rho.MainActivity
import app.rho.R

/**
 * Lightweight on-demand foreground service that keeps the app process and active HTTPS LLM streams
 * alive when the user switches to another app or briefly locks the screen.
 * Automatically stops as soon as all active conversation streams finish.
 */
class RhoStreamService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val activeCount = intent?.getIntExtra(EXTRA_ACTIVE_COUNT, 1) ?: 1
        if (activeCount <= 0) {
            stopSelf()
            return START_NOT_STICKY
        }
        ensureChannel()
        val notification = buildNotification(activeCount)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        return START_NOT_STICKY
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "后台生成保活",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "模型生成回复期间保持后台网络连接不断开"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(activeCount: Int): Notification {
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val contentText = if (activeCount > 1) {
            "正在后台为 $activeCount 个会话生成回复…"
        } else {
            "正在后台生成回复，切出应用不会中断"
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_rho_logo)
            .setContentTitle("Rho")
            .setContentText(contentText)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(pendingIntent)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "rho_streaming_keepalive"
        private const val NOTIFICATION_ID = 1001
        private const val EXTRA_ACTIVE_COUNT = "active_count"

        @Volatile
        private var currentActiveCount: Int = 0

        @Volatile
        private var foregroundServiceRunning: Boolean = false

        fun syncActiveStreams(context: Context, activeCount: Int) {
            val clamped = activeCount.coerceAtLeast(0)
            currentActiveCount = clamped
            if (clamped <= 0) {
                stopKeepAlive(context)
            } else if (!ReplyNotificationHelper.isAppInForeground()) {
                startKeepAlive(context, clamped)
            }
        }

        fun onAppEnteredForeground(context: Context) {
            if (foregroundServiceRunning) {
                stopKeepAlive(context)
            }
        }

        fun onAppLeavingForeground(context: Context) {
            val count = currentActiveCount
            if (count > 0) {
                startKeepAlive(context, count)
            }
        }

        private fun startKeepAlive(context: Context, activeCount: Int) {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, RhoStreamService::class.java).apply {
                putExtra(EXTRA_ACTIVE_COUNT, activeCount)
            }
            try {
                ContextCompat.startForegroundService(appCtx, intent)
                foregroundServiceRunning = true
            } catch (_: Throwable) {
            }
        }

        private fun stopKeepAlive(context: Context) {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, RhoStreamService::class.java).apply {
                putExtra(EXTRA_ACTIVE_COUNT, 0)
            }
            foregroundServiceRunning = false
            try {
                appCtx.stopService(intent)
            } catch (_: Throwable) {
            }
        }
    }
}
