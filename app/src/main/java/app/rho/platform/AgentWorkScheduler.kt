package app.rho.platform

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import app.rho.core.model.AgentScheduleCalculator
import app.rho.core.model.AgentSettings
import app.rho.core.model.AgentTask
import java.util.concurrent.TimeUnit
import app.rho.ui.data.AgentAlarmReceiver
import app.rho.ui.data.AgentTaskWorker

/**
 * Coordinates Android background scheduling for `rho agent`:
 * - A single unique [WorkManager] periodic sweep (15 min minimum interval, [NetworkType.CONNECTED])
 *   handling interval watchers and fallback execution.
 * - An [AlarmManager] wake-up for the nearest upcoming timed task or proactive check-in slot,
 *   which dispatches an expedited [OneTimeWorkRequest] to [AgentTaskWorker].
 */
object AgentWorkScheduler {
    const val PERIODIC_SWEEP_WORK_NAME = "rho_agent_periodic_sweep"
    const val IMMEDIATE_SWEEP_WORK_NAME = "rho_agent_immediate_sweep"
    const val ACTION_AGENT_ALARM_TICK = "app.rho.action.AGENT_ALARM_TICK"
    private const val ALARM_REQUEST_CODE = 41_001

    fun syncSchedules(
        context: Context,
        tasks: List<AgentTask>,
        settings: AgentSettings,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val appCtx = context.applicationContext
        val norm = settings.normalized()
        val enabledTasks = tasks.filter { it.enabled }
        val hasAnyActiveWork = enabledTasks.isNotEmpty() || norm.checkInEnabled

        val wm = runCatching { WorkManager.getInstance(appCtx) }.getOrNull()
        if (wm != null) {
            if (hasAnyActiveWork) {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
                val periodic = PeriodicWorkRequestBuilder<AgentTaskWorker>(
                    15L, TimeUnit.MINUTES,
                    5L, TimeUnit.MINUTES,
                )
                    .setConstraints(constraints)
                    .build()
                wm.enqueueUniquePeriodicWork(
                    PERIODIC_SWEEP_WORK_NAME,
                    ExistingPeriodicWorkPolicy.KEEP,
                    periodic,
                )
            } else {
                wm.cancelUniqueWork(PERIODIC_SWEEP_WORK_NAME)
            }
        }

        // Find nearest exact/timed wake-up candidate (Once / Daily / Weekly / Check-in)
        val candidates = ArrayList<Long>()
        for (task in enabledTasks) {
            if (task.isExactAlarmCandidate) {
                val next = task.nextRunAtMs ?: AgentScheduleCalculator.computeInitialNextRunMs(task.schedule, nowMs)
                if (next > nowMs - 60_000L) {
                    candidates.add(maxOf(next, nowMs + 5_000L))
                }
            }
        }
        AgentScheduleCalculator.nextCheckInEpochMs(norm, nowMs)?.let { candidates.add(it) }

        val nearest = candidates.minOrNull()
        if (nearest != null) {
            scheduleNextAlarm(appCtx, nearest)
        } else {
            cancelNextAlarm(appCtx)
        }
    }

    fun enqueueSweepNow(
        context: Context,
        taskId: String? = null,
        runCheckIn: Boolean = false,
        manualTrigger: Boolean = false,
    ) {
        val appCtx = context.applicationContext
        val wm = runCatching { WorkManager.getInstance(appCtx) }.getOrNull() ?: return
        val data = Data.Builder()
            .apply {
                if (!taskId.isNullOrBlank()) putString(AgentTaskWorker.KEY_TASK_ID, taskId)
                putBoolean(AgentTaskWorker.KEY_RUN_CHECKIN, runCheckIn)
                putBoolean(AgentTaskWorker.KEY_MANUAL_TRIGGER, manualTrigger)
            }
            .build()
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val req = OneTimeWorkRequestBuilder<AgentTaskWorker>()
            .setInputData(data)
            .setConstraints(constraints)
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()
        val uniqueName = if (!taskId.isNullOrBlank()) {
            "rho_agent_task_$taskId"
        } else {
            IMMEDIATE_SWEEP_WORK_NAME
        }
        wm.enqueueUniqueWork(uniqueName, ExistingWorkPolicy.REPLACE, req)
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val pm = context.getSystemService(PowerManager::class.java) ?: return false
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun openBatteryOptimizationSettings(context: Context) {
        val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: Throwable) {
            val fallback = Intent(Settings.ACTION_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(fallback) }
        }
    }

    private fun scheduleNextAlarm(context: Context, triggerAtEpochMs: Long) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val pi = alarmPendingIntent(context, create = true) ?: return
        val canExact = ReminderStore.canScheduleExact(context)
        try {
            if (canExact) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtEpochMs, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtEpochMs, pi)
            }
        } catch (_: SecurityException) {
            runCatching { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtEpochMs, pi) }
        } catch (_: Throwable) {
        }
    }

    private fun cancelNextAlarm(context: Context) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val pi = alarmPendingIntent(context, create = false) ?: return
        runCatching { am.cancel(pi) }
        pi.cancel()
    }

    private fun alarmPendingIntent(context: Context, create: Boolean): PendingIntent? {
        val intent = Intent(context, AgentAlarmReceiver::class.java).apply {
            action = ACTION_AGENT_ALARM_TICK
        }
        val flags = if (create) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        }
        return PendingIntent.getBroadcast(context, ALARM_REQUEST_CODE, intent, flags)
    }

    fun canScheduleExactAlarms(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true
        } else {
            true
        }
}
