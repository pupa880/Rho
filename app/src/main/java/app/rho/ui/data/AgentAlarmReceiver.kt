package app.rho.ui.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.rho.platform.RhoRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import app.rho.platform.AgentWorkScheduler

/**
 * Receives timed `rho agent` alarms and device boot/update broadcasts to trigger WorkManager sweeps
 * and restore background schedules.
 */
class AgentAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val appCtx = context.applicationContext
        when (action) {
            AgentWorkScheduler.ACTION_AGENT_ALARM_TICK -> {
                AgentWorkScheduler.enqueueSweepNow(appCtx)
            }
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED",
            -> {
                val pending = goAsync()
                CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                    try {
                        val repo = RhoRuntime.getOrInit(appCtx)
                        AgentWorkScheduler.syncSchedules(appCtx, repo.agentTasks.value, repo.agentSettings.value)
                    } finally {
                        pending.finish()
                    }
                }
            }
        }
    }
}
