package app.rho.ui

import android.app.Application
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.rho.core.data.RhoRepository
import app.rho.ui.components.LoadingFeedback
import app.rho.ui.components.RetryFeedback
import app.rho.ui.components.installRhoImageLoader
import app.rho.ui.data.AndroidDeviceDriver
import app.rho.ui.data.AndroidImageCompressor
import app.rho.ui.data.AndroidKeystoreCredentialStore
import app.rho.ui.data.AndroidPdfToolDriver
import app.rho.ui.theme.RhoTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

internal sealed interface StartupState {
    data object Loading : StartupState
    data object Failed : StartupState
    class Ready(val repository: RhoRepository) : StartupState
}

// Keep initialization across configuration changes. Never publish empty placeholder stores:
// the initial navigation decision, draft tools and scroll target all depend on real data.
internal class StartupViewModel(application: Application) : AndroidViewModel(application) {
    private val current = MutableStateFlow<StartupState>(StartupState.Loading)
    val state = current.asStateFlow()

    init { load() }

    fun retry() {
        if (current.compareAndSet(StartupState.Failed, StartupState.Loading)) load()
    }

    private fun load() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val app = getApplication<Application>()
                val repository = RhoRepository(
                    dataDir = File(app.filesDir, "rho"),
                    credentialStore = AndroidKeystoreCredentialStore(app),
                    persistDispatcher = Dispatchers.IO,
                    imageCompressor = AndroidImageCompressor,
                    pdfDriver = AndroidPdfToolDriver(app),
                    deviceDriver = AndroidDeviceDriver(app),
                    cacheDir = File(app.cacheDir, "connector_cache"),
                    deferModelCache = true,
                )
                val settings = repository.settings
                installRhoImageLoader { settings.value.defaultUserAgent }
                current.value = StartupState.Ready(repository)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                current.compareAndSet(StartupState.Loading, StartupState.Failed)
            }
        }
    }
}

@Composable
internal fun StartupScreen(failed: Boolean, retry: () -> Unit) {
    RhoTheme {
        Surface(Modifier.fillMaxSize()) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically),
            ) {
                RhoMark(size = 68.dp)
                if (failed) RetryFeedback("无法加载本地数据", retry)
                else LoadingFeedback("正在加载会话…", immediate = true)
            }
        }
    }
}
