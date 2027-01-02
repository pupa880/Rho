package app.rho.ui.data

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.rho.MainActivity
import app.rho.R
import app.rho.core.protocol.connectors.device.ReminderRepeat
import app.rho.core.protocol.connectors.device.ScheduledReminder
import java.time.Instant
import java.time.ZoneId
import app.rho.platform.ReminderStore

/**
 * Private receiver that posts scheduled reminder notifications and advances repeating reminders.
 */
class DeviceReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ReminderStore.ACTION_FIRE_REMINDER) return
        val reminderId = intent.getStringExtra(ReminderStore.EXTRA_REMINDER_ID) ?: return
        val store = ReminderStore(context)
        val reminder = store.loadAll().firstOrNull { it.id == reminderId } ?: return

        postNotification(context, reminder)

        val repeat = ReminderRepeat.parse(reminder.repeat) ?: ReminderRepeat.NONE
        if (repeat == ReminderRepeat.NONE) {
            store.remove(reminder.id)
        } else {
            val nextTrigger = nextRepeatEpochMs(reminder.triggerAtEpochMs, repeat)
            val updated = reminder.copy(
                triggerAtEpochMs = nextTrigger,
                exact = ReminderStore.canScheduleExact(context),
            )
            store.upsert(updated)
            val usedExact = ReminderStore.scheduleAlarm(context, updated)
            if (usedExact != updated.exact) {
                store.upsert(updated.copy(exact = usedExact))
            }
        }
    }

    private fun postNotification(context: Context, reminder: ScheduledReminder) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        ensureChannel(nm)

        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentIntent = PendingIntent.getActivity(
            context,
            reminder.id.hashCode(),
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_rho_logo)
            .setContentTitle(reminder.title)
            .apply {
                if (reminder.body.isNotBlank()) {
                    setContentText(reminder.body)
                    setStyle(NotificationCompat.BigTextStyle().bigText(reminder.body))
                }
            }
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(contentIntent)
            .build()

        // Offset notification IDs away from RhoStreamService (1001).
        val notifId = NOTIFICATION_ID_BASE + (reminder.id.hashCode() and 0x7FFF)
        nm.notify(notifId, notif)
    }

    private fun ensureChannel(nm: NotificationManager) {
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "定时提醒",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "由本机能力连接器安排的定时通知提醒"
        }
        nm.createNotificationChannel(channel)
    }

    companion object {
        const val CHANNEL_ID = "rho_reminders"
        private const val NOTIFICATION_ID_BASE = 20_000

        internal fun nextRepeatEpochMs(fromEpochMs: Long, repeat: ReminderRepeat): Long {
            val zone = ZoneId.systemDefault()
            val now = System.currentTimeMillis()
            var candidate = Instant.ofEpochMilli(fromEpochMs).atZone(zone)
            do {
                candidate = when (repeat) {
                    ReminderRepeat.DAILY -> candidate.plusDays(1)
                    ReminderRepeat.WEEKLY -> candidate.plusWeeks(1)
                    ReminderRepeat.NONE -> return fromEpochMs
                }
            } while (candidate.toInstant().toEpochMilli() <= now)
            return candidate.toInstant().toEpochMilli()
        }
    }
}

/**
 * Restores persisted reminders after reboot, app upgrade, or exact-alarm permission changes.
 */
class DeviceReminderBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED &&
            action != "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"
        ) {
            return
        }
        val store = ReminderStore(context)
        val now = System.currentTimeMillis()
        for (reminder in store.loadAll()) {
            val repeat = ReminderRepeat.parse(reminder.repeat) ?: ReminderRepeat.NONE
            val target = if (reminder.triggerAtEpochMs > now) {
                reminder
            } else if (repeat != ReminderRepeat.NONE) {
                reminder.copy(triggerAtEpochMs = DeviceReminderReceiver.nextRepeatEpochMs(reminder.triggerAtEpochMs, repeat))
            } else {
                store.remove(reminder.id)
                continue
            }
            val exact = ReminderStore.scheduleAlarm(context, target)
            if (exact != reminder.exact || target.triggerAtEpochMs != reminder.triggerAtEpochMs) {
                store.upsert(target.copy(exact = exact))
            }
        }
    }
}
