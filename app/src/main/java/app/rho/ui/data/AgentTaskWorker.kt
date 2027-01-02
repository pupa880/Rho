package app.rho.ui.data

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import app.rho.core.data.ProactiveNotificationEvent
import app.rho.ui.ReplyNotificationHelper
import app.rho.platform.RhoRuntime
import kotlinx.coroutines.CancellationException
import app.rho.platform.AgentWorkScheduler

/**
 * WorkManager worker executing due `rho agent` watchers, scheduled tasks, and proactive check-ins
 * through the shared process-level [RhoRuntime].
 */
class AgentTaskWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val taskId = inputData.getString(KEY_TASK_ID)?.takeIf { it.isNotBlank() }
        val runCheckIn = inputData.getBoolean(KEY_RUN_CHECKIN, false)
        val manual = inputData.getBoolean(KEY_MANUAL_TRIGGER, false)

        return try {
            val repo = RhoRuntime.getOrInit(applicationContext)
            repo.modelRegistry.ensureCacheLoaded()

            val notifications = mutableListOf<ProactiveNotificationEvent>()
            var shouldRetry = false
            when {
                taskId != null -> {
                    val outcome = repo.agentTaskExecutor.executeTask(taskId, manualTrigger = manual)
                    outcome.notification?.let(notifications::add)
                    if (outcome.isTransientNetworkError) shouldRetry = true
                }
                runCheckIn -> {
                    val outcome = repo.agentTaskExecutor.executeCheckIn(manualTrigger = manual)
                    outcome.notification?.let(notifications::add)
                    if (outcome.isTransientNetworkError) shouldRetry = true
                }
                else -> {
                    val (dueNotifs, dueRetry) = repo.agentTaskExecutor.runDueWork()
                    notifications.addAll(dueNotifs)
                    shouldRetry = dueRetry
                }
            }

            repo.flushPersistence()
            for (notif in notifications) {
                ReplyNotificationHelper.notifyProactiveAgent(
                    context = applicationContext,
                    title = notif.title,
                    body = notif.body,
                    taskId = notif.taskId,
                    isError = notif.isError,
                    skipIfRhoAgentVisible = repo.isRhoAgentActiveInForeground && ReplyNotificationHelper.isAppInForeground(),
                )
            }
            AgentWorkScheduler.syncSchedules(
                context = applicationContext,
                tasks = repo.agentTasks.value,
                settings = repo.agentSettings.value,
            )
            if (shouldRetry && runAttemptCount < MAX_NETWORK_RETRIES) Result.retry() else Result.success()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            Result.retry()
        }
    }

    companion object {
        const val KEY_TASK_ID = "task_id"
        const val KEY_RUN_CHECKIN = "run_checkin"
        const val KEY_MANUAL_TRIGGER = "manual_trigger"
        private const val MAX_NETWORK_RETRIES = 4
    }
}
