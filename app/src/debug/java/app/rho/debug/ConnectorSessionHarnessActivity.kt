package app.rho.debug

import android.os.Bundle
import android.webkit.CookieManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import app.rho.core.data.RhoRepository
import app.rho.core.model.ConnectorId
import app.rho.platform.AndroidKeystoreCredentialStore
import app.rho.ui.screens.ConnectorWebViewLoginConfigs
import app.rho.ui.theme.RhoTheme
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Debug-only session regression page. Reports status only, never credentials or account data. */
class ConnectorSessionHarnessActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        var report by mutableStateOf("正在检查已保存的连接器登录态…")
        setContent {
            RhoTheme {
                Surface(Modifier.fillMaxSize()) {
                    Text(report, Modifier.verticalScroll(rememberScrollState()).padding(24.dp))
                }
            }
        }
        lifecycleScope.launch {
            // Normal checks never consult browser cookies: a cold-start pass must use Keystore only.
            val repairCookie = if (intent.getBooleanExtra("repair_from_browser", false)) {
                CookieManager.getInstance().getCookie(ConnectorWebViewLoginConfigs.WEIBO.cookieUrl)
            } else null
            report = withContext(Dispatchers.IO) {
                val lines = mutableListOf<String>()
                try {
                    val repository = RhoRepository(
                        dataDir = File(filesDir, "rho"),
                        credentialStore = AndroidKeystoreCredentialStore(this@ConnectorSessionHarnessActivity),
                        persistDispatcher = Dispatchers.IO,
                        deferModelCache = true,
                    )
                    if (intent.getBooleanExtra("bili_followings", false)) {
                        return@withContext checkBiliFollowings(repository).also { File(filesDir, "bili-followings-check.txt").writeText(it) }
                    }
                    if (!repairCookie.isNullOrBlank()) {
                        val repaired = repository.connectorAuth.saveWeiboCookie(repairCookie)
                        repository.flushPersistence()
                        lines += "Weibo browser session recovery: ${if (repaired.isSuccess) "PASS" else "FAIL"}"
                    }
                    ConnectorId.entries.forEach { id ->
                        val context = repository.connectorStore.connectorContextFor(id)
                        lines += "${id.label}: ${if (context.isLoggedIn) "saved session available" else "not logged in / skipped"}"
                    }
                    val commands = linkedMapOf(
                        ConnectorId.WEIBO to listOf(
                            "weibo hot --limit 1", "weibo me info", "weibo search 测试 --limit 1",
                            "weibo feed --limit 1", "weibo me timeline --limit 1",
                        ),
                        ConnectorId.BILIBILI to listOf("bili me info"),
                        ConnectorId.DOUBAN to listOf("douban me info"),
                        ConnectorId.HUPU to listOf("hupu me info"),
                    )
                    commands.forEach { (id, checks) ->
                        if (!repository.connectorStore.connectorContextFor(id).isLoggedIn) return@forEach
                        for (command in checks) {
                            val result = repository.cliRouter.execute(
                                "$command --no-cache", setOf(id), repository.connectorStore::connectorContextFor,
                            )
                            lines += "$command: ${if (result.isError) "FAIL (${result.errorCode})" else "PASS"}"
                            val progress = lines.joinToString("\n")
                            withContext(Dispatchers.Main) { report = progress + "\n检查中…" }
                        }
                    }
                    repository.flushPersistence()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lines += "Check failed: ${e.javaClass.simpleName}"
                }
                lines += "Checks complete."
                lines.joinToString("\n").also { File(filesDir, "connector-session-check.txt").writeText(it) }
            }
        }
    }
}
