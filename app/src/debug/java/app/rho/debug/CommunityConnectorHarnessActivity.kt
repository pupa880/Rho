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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import app.rho.core.data.RhoRepository
import app.rho.core.model.ConnectorId
import app.rho.core.model.CoreJson
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import app.rho.core.protocol.connectors.zhihu.ZhihuRequestSigner
import app.rho.core.protocol.connectors.coolapk.CoolapkCredential
import app.rho.core.protocol.cli.ConnectorWebSession
import okhttp3.Cookie
import java.security.MessageDigest
import okhttp3.HttpUrl.Companion.toHttpUrl
import app.rho.platform.AndroidKeystoreCredentialStore
import app.rho.ui.screens.CoolapkAccessScreen
import app.rho.ui.screens.CoolapkAccessActions
import app.rho.ui.screens.CoolapkVerificationPrompt
import app.rho.ui.screens.ConnectorWebViewLoginConfigs
import app.rho.ui.screens.ConnectorWebViewLoginScreen
import app.rho.ui.theme.RhoTheme
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

/** Debug-only integration probes. Optional login shows the actual production login component. */
class CommunityConnectorHarnessActivity : ComponentActivity() {
    private var report by mutableStateOf("正在准备连接器检查…")
    private var repository by mutableStateOf<RhoRepository?>(null)
    private var login by mutableStateOf<ConnectorId?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        login = ConnectorId.fromCommandName(intent.getStringExtra("login"))
        setContent {
            RhoTheme {
                val repo = repository
                val id = login
                if (repo != null && intent.getBooleanExtra("prompt_check", false)) {
                    val requested by repo.coolapkVerificationRequested.collectAsState()
                    if (requested) CoolapkVerificationPrompt(
                        onVerify = { repo.connectorAuth.beginCoolapkVerification(); login = ConnectorId.COOLAPK },
                        onDismiss = {
                            repo.connectorAuth.dismissCoolapkVerificationRequest()
                            report = "已选择暂不验证，正在检查连续调用不会重复弹窗…"
                            lifecycleScope.launch(Dispatchers.IO) {
                                repo.cliRouter.execute("coolapk feed 75777647 --no-cache", setOf(ConnectorId.COOLAPK), repo.connectorStore::connectorContextFor)
                                val text = "Declined verification; repeated prompt suppressed: ${!repo.coolapkVerificationRequested.value}"
                                File(filesDir, "coolapk-prompt-check.txt").writeText(text)
                                withContext(Dispatchers.Main) { report = text }
                            }
                        },
                    )
                }
                if (repo != null && id != null) {
                    val config = when (id) {
                        ConnectorId.ZHIHU -> ConnectorWebViewLoginConfigs.ZHIHU
                        ConnectorId.TIEBA -> ConnectorWebViewLoginConfigs.TIEBA
                        ConnectorId.HUPU -> ConnectorWebViewLoginConfigs.HUPU
                        ConnectorId.DOUBAN -> ConnectorWebViewLoginConfigs.DOUBAN
                        else -> ConnectorWebViewLoginConfigs.COOLAPK
                    }
                    if (id == ConnectorId.COOLAPK) CoolapkAccessScreen(
                        CoolapkAccessActions(repo.connectorAuth::saveCoolapkCookie, repo.connectorAuth::prepareCoolapkVerification, repo.connectorAuth::completeCoolapkVerification, repo.connectorAuth::finishCoolapkVerification),
                        onSuccess = { login = null; if (!intent.getBooleanExtra("prompt_check", false)) check() }, onBack = { if (intent.getBooleanExtra("prompt_check", false)) login = null else finish() },
                        startWithVerification = intent.getBooleanExtra("verify", false) || intent.getBooleanExtra("prompt_check", false),
                    ) else ConnectorWebViewLoginScreen(config, onSaveCookie = { cookie ->
                        when (id) {
                            ConnectorId.ZHIHU -> repo.connectorAuth.saveZhihuCookie(cookie)
                            ConnectorId.TIEBA -> repo.connectorAuth.saveTiebaCookie(cookie)
                            ConnectorId.HUPU -> repo.connectorAuth.saveHupuCookie(cookie)
                            ConnectorId.DOUBAN -> repo.connectorAuth.saveDoubanCookie(cookie)
                            else -> repo.connectorAuth.saveCoolapkCookie(cookie)
                        }
                    }, onLoginSuccess = { login = null; check() }, onBack = { finish() })
                } else Surface(Modifier.fillMaxSize()) {
                    Text(report, Modifier.verticalScroll(rememberScrollState()).padding(24.dp))
                }
            }
        }
        lifecycleScope.launch {
            repository = withContext(Dispatchers.IO) {
                RhoRepository(File(filesDir, "rho"), credentialStore = AndroidKeystoreCredentialStore(this@CommunityConnectorHarnessActivity),
                    persistDispatcher = Dispatchers.IO, deferModelCache = true)
            }
            if (intent.getBooleanExtra("prompt_check", false)) {
                report = "正在查询酷安；如需验证，本次工具将等待验证完成后自动继续…"
                val result = withContext(Dispatchers.IO) {
                    repository!!.cliRouter.execute("coolapk feed 75777647 --no-cache", setOf(ConnectorId.COOLAPK), repository!!.connectorStore::connectorContextFor)
                }
                report = if (result.isError) "原查询已结束：${result.output}" else "原查询已自动完成：\n${result.output}"
                withContext(Dispatchers.IO) { File(filesDir, "coolapk-prompt-result.txt").writeText(if (result.isError) "FAIL" else "PASS: original query completed") }
            } else if (intent.getBooleanExtra("diagnose_coolapk_session", false)) diagnoseCoolapkSession()
            else if (intent.getBooleanExtra("diagnose_zhihu_search", false)) diagnoseZhihuSearch()
            else if (intent.getBooleanExtra("repair_douban", false)) {
                val cookie = CookieManager.getInstance().getCookie(ConnectorWebViewLoginConfigs.DOUBAN.cookieUrl).orEmpty()
                withContext(Dispatchers.IO) {
                    val saved = repository!!.connectorAuth.saveDoubanCookie(cookie)
                    repository!!.flushPersistence()
                    File(filesDir, "douban-session-repair.txt").writeText(if (saved.isSuccess) "PASS" else "FAIL: ${saved.exceptionOrNull()?.message}")
                }
                check()
            } else if (intent.getBooleanExtra("diagnose_douban", false)) diagnoseDouban()
            else if (login == null) check()
        }
    }

    private fun diagnoseCoolapkSession() {
        lifecycleScope.launch(Dispatchers.IO) {
            val lines = mutableListOf<String>()
            fun snapshot(label: String) {
                val cred = CoolapkCredential.decode(AndroidKeystoreCredentialStore(this@CommunityConnectorHarnessActivity).getSecret(ConnectorId.COOLAPK))!!
                val web = ConnectorWebSession.parseCookies(cred.cookie)
                val api = cred.apiCookies.mapNotNull { Cookie.parse("https://api.coolapk.com/".toHttpUrl(), it) }
                val ids = api.filter { it.expiresAt > System.currentTimeMillis() }.map { "${it.name}=${it.value};${it.domain};${it.path}" }.sorted()
                val scope = MessageDigest.getInstance("SHA-256").digest((cred.device + "|" + ids.joinToString("|")).encodeToByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
                lines += "$label: browserKeys=${web.keys}; apiAttributes=${api.map { "${it.name}@${it.domain}${it.path}" }}; sameSession=${api.firstOrNull { it.name == "SESSID" }?.value == web["SESSID"]}; proof=${cred.validation != null}; scopeMatches=${cred.validation?.sessionScope == scope}"
            }
            snapshot("before")
            val repo = repository!!
            for (cmd in listOf("coolapk search Android --limit 1", "coolapk feed 75777647", "coolapk app com.coolapk.market")) {
                val result = repo.cliRouter.execute("$cmd --no-cache", setOf(ConnectorId.COOLAPK), repo.connectorStore::connectorContextFor)
                lines += "$cmd: ${if (result.isError) result.output else "PASS"}"
                snapshot("after")
                withContext(Dispatchers.Main) { report = lines.joinToString("\n") }
            }
            File(filesDir, "coolapk-session-diagnostic.txt").writeText(lines.joinToString("\n"))
        }
    }

    private fun diagnoseZhihuSearch() {
        val context = repository!!.connectorStore.connectorContextFor(ConnectorId.ZHIHU)
        lifecycleScope.launch(Dispatchers.IO) {
            val lines = mutableListOf<String>()
            val cookie = context.readCookie().orEmpty()
            val client = OkHttpClient()
            for ((type, vertical) in listOf("general" to "article", "article" to "", "general" to "answer", "answer" to "")) {
                val url = "https://www.zhihu.com/api/v4/search_v3".toHttpUrl().newBuilder()
                    .addQueryParameter("q", "Android").addQueryParameter("t", type).addQueryParameter("limit", "10")
                    .addQueryParameter("search_source", "Filter").addQueryParameter("gk_version", "gz-gaokao").addQueryParameter("correction", "1")
                    .apply { if (vertical.isNotBlank()) addQueryParameter("vertical", vertical) }.build()
                val request = Request.Builder().url(url).header("Cookie", cookie).header("User-Agent", context.defaultUserAgent).header("Referer", "https://www.zhihu.com/")
                ZhihuRequestSigner.headers(url, cookie).forEach { (k, v) -> request.header(k, v) }
                try {
                    client.newCall(request.build()).execute().use { response ->
                        val root = CoreJson.Default.parseToJsonElement(response.body.string()).jsonObject
                        val entries = (root["data"] as? JsonArray).orEmpty().mapNotNull { raw ->
                            val obj = raw as? JsonObject ?: return@mapNotNull null
                            val target = (obj["target"] ?: obj["object"] ?: obj) as? JsonObject ?: return@mapNotNull null
                            "${target["type"]?.jsonPrimitive?.content}:${target["id"]?.jsonPrimitive?.content}"
                        }
                        lines += "t=$type vertical=$vertical: HTTP ${response.code}; entries=$entries"
                    }
                } catch (e: Exception) { lines += "t=$type vertical=$vertical: ${e.javaClass.simpleName}" }
                withContext(Dispatchers.Main) { report = lines.joinToString("\n") }
            }
            File(filesDir, "zhihu-search-diagnostic.txt").writeText(lines.joinToString("\n"))
        }
    }

    private fun diagnoseDouban() {
        val manager = CookieManager.getInstance()
        val targets = listOf(
            "https://m.douban.com/rexxar/api/v2/~me", "https://m.douban.com/mine/",
            "https://www.douban.com/mine/", "https://m.douban.com/rexxar/api/v2/user/~me",
            "https://m.douban.com/rexxar/api/v2/search?q=Android&type=all&start=0&count=1",
        )
        val cookies = targets.associateWith { manager.getCookie(it).orEmpty() }
        lifecycleScope.launch(Dispatchers.IO) {
            val client = OkHttpClient.Builder().followRedirects(false).build()
            val lines = mutableListOf<String>()
            for (url in targets) {
                try {
                    val request = Request.Builder().url(url).header("Cookie", cookies.getValue(url)).header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/117.0.0.0 Mobile Safari/537.36")
                        .header("Referer", "https://m.douban.com/mine/").build()
                    client.newCall(request).execute().use { response ->
                        val names = app.rho.core.protocol.cli.ConnectorWebSession.parseCookies(cookies.getValue(url)).keys
                        val location = response.header("Location").orEmpty()
                        val root = runCatching { CoreJson.Default.parseToJsonElement(response.body.string()) as? JsonObject }.getOrNull()
                        lines += "${URI(url).host}${URI(url).path}: HTTP ${response.code}; cookieNames=$names; profileRedirect=${location.contains("/people/")}; loginRedirect=${location.contains("login")}; code=${root?.get("code")}; userIdPresent=${root?.containsKey("id")}; keys=${root?.keys}"
                    }
                } catch (e: Exception) { lines += "${URI(url).path}: ${e.javaClass.simpleName}" }
                withContext(Dispatchers.Main) { report = lines.joinToString("\n") }
            }
            File(filesDir, "douban-auth-diagnostic.txt").writeText(lines.joinToString("\n"))
        }
    }

    private fun check() {
        val repo = repository ?: return
        lifecycleScope.launch(Dispatchers.IO) {
            val lines = mutableListOf<String>()
            suspend fun run(id: ConnectorId, command: String): JsonObject? {
                val result = repo.cliRouter.execute("$command --json --no-cache", setOf(id), repo.connectorStore::connectorContextFor)
                val parsed = if (result.isError) null else runCatching { CoreJson.Default.parseToJsonElement(result.output) }.getOrNull()
                val root = parsed as? JsonObject
                val count = ((root?.get("items") ?: root?.get("posts") ?: root?.get("comments")) as? JsonArray)?.size ?: (parsed as? JsonArray)?.size
                val textSize = (root?.get("text") as? JsonPrimitive)?.contentOrNull?.length
                val detail = count?.let { " ($it items)" } ?: textSize?.let { " ($it text characters)" }.orEmpty()
                lines += "$command: ${if (result.isError) "FAIL ${result.errorCode}: ${result.output.take(260)}" else "PASS$detail"}"
                withContext(Dispatchers.Main) { report = lines.joinToString("\n") + "\n检查中…" }
                return root
            }
            fun JsonObject.firstId(): String? = (get("items") as? JsonArray)?.firstOrNull()?.jsonObject?.get("id")?.jsonPrimitive?.content
            try {
                val tieba = ConnectorId.TIEBA
                run(tieba, "tieba search Android --limit 2")
                val threads = run(tieba, "tieba forum android --limit 2")
                threads?.firstId()?.let { tid ->
                    val posts = run(tieba, "tieba thread $tid --limit 10")
                    val withReplies = posts?.get("items")?.jsonArray?.firstOrNull { (it.jsonObject["replyCount"]?.jsonPrimitive?.longOrNull ?: 0) > 0 }?.jsonObject?.get("id")?.jsonPrimitive?.content
                    (withReplies ?: posts?.firstId())?.let { pid -> run(tieba, "tieba replies $tid --post $pid --limit 2") }
                }
                val coolapk = ConnectorId.COOLAPK
                val feeds = run(coolapk, "coolapk search Android --limit 5")
                val commented = feeds?.get("items")?.jsonArray?.firstOrNull { (it.jsonObject["replyCount"]?.jsonPrimitive?.longOrNull ?: 0) > 0 }?.jsonObject?.get("id")?.jsonPrimitive?.content
                (commented ?: feeds?.firstId())?.let { id ->
                    run(coolapk, "coolapk feed $id")
                    val comments = run(coolapk, "coolapk comments $id --limit 2")
                    comments?.firstId()?.let { run(coolapk, "coolapk replies $it --limit 2") }
                }
                val users = run(coolapk, "coolapk search Android --type user --limit 1")
                users?.firstId()?.let { run(coolapk, "coolapk user $it") }
                run(coolapk, "coolapk app com.coolapk.market")
                if (repo.connectorStore.connectorContextFor(coolapk).isLoggedIn) run(coolapk, "coolapk me info")
                val zhihu = ConnectorId.ZHIHU
                if (repo.connectorStore.connectorContextFor(zhihu).isLoggedIn) {
                    run(zhihu, "zhihu me info")
                    val articles = run(zhihu, "zhihu search Android --type article --limit 10")
                    articles?.get("items")?.jsonArray?.firstOrNull { it.jsonObject["type"]?.jsonPrimitive?.content == "article" }
                        ?.jsonObject?.get("id")?.jsonPrimitive?.content?.let { run(zhihu, "zhihu article $it") }
                    run(zhihu, "zhihu search Android --limit 2")
                    val search = run(zhihu, "zhihu search Android --type question --limit 2")
                    val first = search?.get("items")?.jsonArray?.firstOrNull()?.jsonObject
                    val question = first?.get("questionId")?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                        ?: if (first?.get("type")?.jsonPrimitive?.content == "question") first["id"]?.jsonPrimitive?.content else null
                    if (question != null) {
                        run(zhihu, "zhihu question info $question")
                        val answers = run(zhihu, "zhihu question answers $question --limit 2")
                        answers?.firstId()?.let { id -> run(zhihu, "zhihu answer $id"); run(zhihu, "zhihu comments $id --limit 2") }
                    }
                } else lines += "Zhihu: sign-in required; authenticated probes skipped."
                val extra = mapOf(
                    ConnectorId.HUPU to listOf("hupu hot --limit 2", "hupu search Android --limit 2", "hupu me info"),
                    ConnectorId.DOUBAN to listOf("douban search 三体 --type movie --count 2", "douban info movie 1292052", "douban comments movie 1292052 --count 2", "douban chart movie_top250 --count 2", "douban rating movie 1292052", "douban reviews movie 1292052 --count 2", "douban me info"),
                )
                for ((id, commands) in extra) for (command in commands) {
                    if (!command.endsWith("me info") || repo.connectorStore.connectorContextFor(id).isLoggedIn) run(id, command)
                }
                val hupuSearch = run(ConnectorId.HUPU, "hupu search 篮球 --limit 2")
                val hupuId = hupuSearch?.get("posts")?.jsonArray?.firstOrNull()?.jsonObject?.get("tid")?.jsonPrimitive?.content
                if (hupuId != null) {
                    run(ConnectorId.HUPU, "hupu post $hupuId")
                    run(ConnectorId.HUPU, "hupu comments $hupuId --limit 2")
                }
                if (repo.connectorStore.connectorContextFor(ConnectorId.DOUBAN).isLoggedIn) run(ConnectorId.DOUBAN, "douban search 三体 --type all --count 2")
                repo.flushPersistence()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { lines += "Check failed: ${e.javaClass.simpleName}" }
            lines += "Checks complete."
            val text = lines.joinToString("\n")
            File(filesDir, "community-connectors-check.txt").writeText(text)
            withContext(Dispatchers.Main) { report = text }
        }
    }
}
