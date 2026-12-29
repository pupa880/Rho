package app.rho.ui

import android.content.Context
import app.rho.core.data.RhoRepository
import app.rho.ui.components.installRhoImageLoader
import app.rho.ui.data.AgentWorkScheduler
import app.rho.ui.data.AndroidDeviceDriver
import app.rho.ui.data.AndroidImageCompressor
import app.rho.ui.data.AndroidImageToolDriver
import app.rho.ui.data.AndroidKeystoreCredentialStore
import app.rho.ui.data.AndroidPdfToolDriver
import kotlinx.coroutines.Dispatchers
import java.io.File

/**
 * Process-level singleton hosting the shared [RhoRepository] instance so foreground UI
 * (`MainActivity` / `RhoViewModel`) and background workers (`AgentTaskWorker` / `AgentAlarmReceiver`)
 * always operate on the exact same in-memory StateFlows and serialized JSON disk queue.
 */
object RhoRuntime {
    private val lock = Any()

    @Volatile
    private var repository: RhoRepository? = null

    fun getOrInit(context: Context): RhoRepository {
        repository?.let { return it }
        return synchronized(lock) {
            repository?.let { return it }
            val appCtx = context.applicationContext
            val repo = RhoRepository(
                dataDir = File(appCtx.filesDir, "rho"),
                credentialStore = AndroidKeystoreCredentialStore(appCtx),
                persistDispatcher = Dispatchers.IO,
                imageCompressor = AndroidImageCompressor,
                imageDriver = AndroidImageToolDriver,
                pdfDriver = AndroidPdfToolDriver(appCtx),
                deviceDriver = AndroidDeviceDriver(appCtx),
                cacheDir = File(appCtx.cacheDir, "connector_cache"),
                deferModelCache = true,
            )
            installRhoImageLoader { repo.settings.value.defaultUserAgent }
            repo.onAgentScheduleChanged = {
                AgentWorkScheduler.syncSchedules(appCtx, repo.agentTasks.value, repo.agentSettings.value)
            }
            repository = repo
            AgentWorkScheduler.syncSchedules(appCtx, repo.agentTasks.value, repo.agentSettings.value)
            repo
        }
    }

    fun peekOrNull(): RhoRepository? = repository
}
