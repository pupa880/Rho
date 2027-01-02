package app.rho

import android.app.Application
import app.rho.platform.RhoRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class RhoApplication : Application() {
    private val bootScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        // Warm the process-level singleton off the main thread so cold starts remain instant
        // and background schedules stay synchronized.
        bootScope.launch {
            runCatching { RhoRuntime.getOrInit(applicationContext) }.getOrNull()
        }
    }
}
