package app.rho.debug

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import app.rho.core.data.RhoRepository
import app.rho.core.model.ConnectorConfig
import app.rho.core.model.ConnectorId
import app.rho.platform.AndroidKeystoreCredentialStore
import app.rho.ui.screens.ConnectorCacheUiState
import app.rho.ui.screens.ConnectorDetailActions
import app.rho.ui.screens.ConnectorDetailScreen
import app.rho.ui.screens.ConnectorDetailUiState
import app.rho.ui.screens.ConnectorsSettingsActions
import app.rho.ui.screens.ConnectorsSettingsScreen
import app.rho.ui.screens.ConnectorsSettingsUiState
import app.rho.ui.theme.RhoTheme
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Reuses production connector screens; permission edits here stay in memory. */
class ThsConnectorHarnessActivity : ComponentActivity() {
    private var repository by mutableStateOf<RhoRepository?>(null)
    private var report by mutableStateOf("正在准备同花顺连接器…")
    private var page by mutableStateOf("detail")
    private val id = ConnectorId.TONGHUASHUN

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = intent.getStringExtra("mode") ?: "detail"
        setContent {
            RhoTheme {
                val repo = repository
                when {
                    repo == null || page == "checks" -> Surface(Modifier.fillMaxSize()) {
                        Text(report, Modifier.verticalScroll(rememberScrollState()).padding(24.dp))
                    }
                    page == "list" -> {
                        val configs by repo.connectorConfigs.collectAsState()
                        val stats by repo.connectorCacheStats.collectAsState()
                        ConnectorsSettingsScreen(
                            state = ConnectorsSettingsUiState(
                                connectorConfigs = configs,
                                enabledConnectors = setOf(id),
                                permissionsFor = repo.connectorStore::permissionsForConnector,
                                cacheState = ConnectorCacheUiState(true, stats),
                            ),
                            actions = ConnectorsSettingsActions(
                                onToggleCacheEnabled = {},
                                onRefreshCacheStats = {},
                                onClearCache = {},
                                onOpenConnector = { if (it == id) page = "detail" },
                                onBack = { finish() },
                            ),
                        )
                    }
                    else -> {
                        val perms = remember(repo) { repo.connectorStore.permissionsForConnector(id) }
                        var config by remember { mutableStateOf(ConnectorConfig(id)) }
                        var isEnabled by remember { mutableStateOf(true) }
                        ConnectorDetailScreen(
                            state = ConnectorDetailUiState(
                                connectorId = id,
                                config = config,
                                isEnabled = isEnabled,
                                permissions = perms,
                                howItWorksText = repo.connectorStore.connectorHowItWorksText(id),
                            ),
                            actions = ConnectorDetailActions(
                                onToggleEnabled = { isEnabled = it },
                                onTogglePermission = { permission ->
                                    val enabled = config.effectivePermissions(perms).toMutableSet()
                                    if (!enabled.add(permission)) enabled.remove(permission)
                                    config = config.copy(enabledPermissions = enabled)
                                },
                                onSetPermissions = { permissions, enabled ->
                                    val selected = config.effectivePermissions(perms)
                                    config = config.copy(enabledPermissions = if (enabled) selected + permissions else selected - permissions.toSet())
                                },
                                onLogin = {},
                                onLogout = {},
                                onBack = { page = "list" },
                            ),
                        )
                    }
                }
            }
        }
        lifecycleScope.launch {
            repository = withContext(Dispatchers.IO) {
                RhoRepository(File(filesDir, "rho"), credentialStore = AndroidKeystoreCredentialStore(this@ThsConnectorHarnessActivity),
                    persistDispatcher = Dispatchers.IO, deferModelCache = true)
            }
            if (page == "checks") check()
        }
    }

    private suspend fun check() = withContext(Dispatchers.IO) {
        val repo = repository!!
        val commands = intent.getStringExtra("command")?.let(::listOf) ?: listOf(
            "ths quote 600519", "ths quote sh000001", "ths kline 600519 --limit 2",
            "ths kline 000001 --period 5min --limit 2", "ths board list --keyword 半导体 --limit 2",
            "ths board list --type concept --keyword 阿里 --limit 2",
            "ths board info industry:881121", "ths board info concept:301558",
            "ths board kline industry:881121 --limit 2", "ths board kline concept:301558 --limit 2",
        )
        val lines = mutableListOf<String>()
        for ((index, command) in commands.withIndex()) {
            withContext(Dispatchers.Main) { report = "正在检查 ${index + 1}/${commands.size}：$command\n\n" + lines.joinToString("\n\n") }
            val result = repo.cliRouter.execute("$command --json --no-cache", setOf(id), repo.connectorStore::connectorContextFor)
            lines += "${if (result.isError) "FAIL" else "PASS"} $command\n${result.output}"
            File(filesDir, "ths-connector-check.txt").writeText(lines.joinToString("\n\n"))
        }
        lines += "Checks complete."
        val text = lines.joinToString("\n\n")
        File(filesDir, "ths-connector-check.txt").writeText(text)
        withContext(Dispatchers.Main) { report = text }
    }
}
