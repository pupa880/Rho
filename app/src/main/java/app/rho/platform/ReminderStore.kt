package app.rho.platform

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import app.rho.core.model.CoreJson
import app.rho.core.model.writeTextAtomically
import app.rho.core.protocol.connectors.device.ScheduledReminder
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import app.rho.ui.data.DeviceReminderReceiver

/**
 * Lightweight atomic JSON store for scheduled local reminders, plus AlarmManager helpers
 * shared between [AndroidDeviceDriver] and [DeviceReminderReceiver].
 */
internal class ReminderStore(context: Context) {
    private val file = File(File(context.filesDir, "rho"), "device_reminders.json")
    private val lock = Any()

    fun loadAll(): List<ScheduledReminder> = synchronized(lock) {
        if (!file.exists()) return emptyList()
        runCatching {
            CoreJson.Default.decodeFromString(ListSerializer(ScheduledReminder.serializer()), file.readText())
        }.getOrDefault(emptyList())
    }

    fun upsert(reminder: ScheduledReminder) = synchronized(lock) {
        val next = loadAll().filterNot { it.id == reminder.id } + reminder
        saveAllLocked(next)
    }

    fun remove(id: String): ScheduledReminder? = synchronized(lock) {
        val existing = loadAll()
        val removed = existing.firstOrNull { it.id == id } ?: return null
        saveAllLocked(existing.filterNot { it.id == id })
        removed
    }

    private fun saveAllLocked(items: List<ScheduledReminder>) {
        val content = CoreJson.Default.encodeToString(ListSerializer(ScheduledReminder.serializer()), items)
        writeTextAtomically(file, content)
    }

    companion object {
        const val ACTION_FIRE_REMINDER = "app.rho.action.FIRE_REMINDER"
        const val EXTRA_REMINDER_ID = "reminder_id"

        fun canScheduleExact(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
            val am = context.getSystemService(AlarmManager::class.java) ?: return false
            return am.canScheduleExactAlarms()
        }

        fun scheduleAlarm(context: Context, reminder: ScheduledReminder): Boolean {
            val appCtx = context.applicationContext
            val am = appCtx.getSystemService(AlarmManager::class.java) ?: return false
            val pi = buildPendingIntent(appCtx, reminder.id)
            val exact = canScheduleExact(appCtx)
            try {
                if (exact) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, reminder.triggerAtEpochMs, pi)
                    return true
                }
            } catch (_: SecurityException) {
                // Fall back to inexact alarm if exact alarm access was revoked between check and call.
            }
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, reminder.triggerAtEpochMs, pi)
            return false
        }

        fun cancelAlarm(context: Context, reminderId: String) {
            val appCtx = context.applicationContext
            val am = appCtx.getSystemService(AlarmManager::class.java) ?: return
            val pi = buildPendingIntent(appCtx, reminderId)
            am.cancel(pi)
            pi.cancel()
        }

        private fun buildPendingIntent(context: Context, reminderId: String): PendingIntent {
            val intent = Intent(context, DeviceReminderReceiver::class.java).apply {
                action = ACTION_FIRE_REMINDER
                putExtra(EXTRA_REMINDER_ID, reminderId)
            }
            val requestCode = reminderId.hashCode()
            return PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
    }
}
