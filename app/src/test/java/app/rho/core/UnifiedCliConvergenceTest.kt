package app.rho.core

import app.rho.core.model.BuiltInToolDefinitions
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ConnectorId
import app.rho.core.model.CurlConfig
import app.rho.core.model.UsageEvent
import app.rho.core.model.UsageEventKind
import app.rho.core.model.WebProviderConfig
import app.rho.core.model.WebProviderKind
import app.rho.core.protocol.cli.CliErrorCode
import app.rho.core.protocol.cli.CliExecutionEnv
import app.rho.core.protocol.tools.QuickJsBridgeContext
import app.rho.core.protocol.tools.QuickJsRunner
import app.rho.core.protocol.cli.VirtualCliRouter
import app.rho.core.protocol.cli.VirtualCliToolDefinition
import app.rho.core.protocol.connectors.web.WebCliRuntime
import app.rho.core.protocol.connectors.web.WebToolClient
import app.rho.core.protocol.workspace.WorkspaceFs
import app.rho.shell.core.OkHttpTransport
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList

class UnifiedCliConvergenceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `native tools converge to run_command plus optional read_image and run_js`() {
        val provider = WebProviderConfig(
            id = "ds",
            kind = WebProviderKind.DEEPSEEK,
            name = "DeepSeek",
            baseUrl = "https://api.deepseek.com",
            apiKey = "sk-test",
        )
        val enabled = setOf(
            BuiltInToolId.WORKSPACE,
            BuiltInToolId.WEB_SEARCH,
            BuiltInToolId.WEB_FETCH,
            BuiltInToolId.WEB_IMAGE_SEARCH,
            BuiltInToolId.CURL,
            BuiltInToolId.READ_IMAGE,
            BuiltInToolId.RUN_JS,
        )

        val tools = BuiltInToolDefinitions.forEnabledTools(
            enabledTools = enabled,
            activeProvider = provider,
            enabledConnectors = setOf(ConnectorId.BILIBILI),
            supportsVision = true,
        )
        assertEquals(listOf("read_image", "run_js"), tools.map { it.name })

        val jsDesc = tools.first { it.name == "run_js" }.description
        assertTrue(jsDesc.contains("await cli(command)"))
        assertTrue(jsDesc.contains("fs_read"))
        // CLI command/connector catalog lives once in the Virtual CLI system prompt (avoid duplicating in run_js)
        assertFalse(jsDesc.contains("`bili`"))
        assertFalse(jsDesc.contains("await curl("))
        assertFalse(jsDesc.contains("await web_search("))

        val runCmd = VirtualCliToolDefinition.runCommand(
            workspaceEnabled = true,
            httpEnabled = true,
            webEnabled = true,
            enabledConnectors = setOf(ConnectorId.BILIBILI),
        )
        assertEquals("run_command", runCmd.name)
        assertTrue(runCmd.description.contains("xh"))
        assertTrue(runCmd.description.contains("web"))
    }

    @Test
    fun `xh via VirtualCliRouter enforces policy, redirects, pipes, and workspace io`() = runTest {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/data.json") { ex ->
            val body = """{"method":"${ex.requestMethod}","items":["alpha","beta"]}""".toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/redir") { ex ->
            ex.responseHeaders.add("Location", "/data.json")
            ex.sendResponseHeaders(302, -1)
            ex.close()
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val ws = WorkspaceFs(tempFolder.newFolder("ws_xh"))
            val router = VirtualCliRouter(
                connectors = emptyList(),
                httpTransport = OkHttpTransport(OkHttpClient()),
            )

            // Private network blocked by default
            val blockedNet = router.execute(
                "xh $base/data.json",
                CliExecutionEnv(
                    workspaceFs = ws,
                    httpEnabled = true,
                    httpConfig = CurlConfig(allowPrivateNetwork = false),
                ),
            )
            assertTrue(blockedNet.isError)

            // Read-only policy blocks POST
            val blockedPost = router.execute(
                "xh POST $base/data.json name=rho",
                CliExecutionEnv(
                    workspaceFs = ws,
                    httpEnabled = true,
                    httpConfig = CurlConfig(allowPrivateNetwork = true, allowWriteMethods = false),
                ),
            )
            assertTrue(blockedPost.isError)

            // GET + follow redirect + jq pipe works seamlessly
            val piped = router.execute(
                "xh -F $base/redir | jq -r '.items[1]'",
                CliExecutionEnv(
                    workspaceFs = ws,
                    httpEnabled = true,
                    httpConfig = CurlConfig(allowPrivateNetwork = true, maxRedirects = 3),
                ),
            )
            assertFalse(piped.output, piped.isError)
            assertEquals("beta\n", piped.output)

            // Calling curl directly reports command not found
            val noCurl = router.execute(
                "curl $base/data.json",
                CliExecutionEnv(workspaceFs = ws, httpEnabled = true),
            )
            assertTrue(noCurl.isError)
            assertEquals(CliErrorCode.UNKNOWN_COMMAND, noCurl.errorCode)

            // Workspace disabled blocks xh -o file write
            val blockedWrite = router.execute(
                "xh -o out.json $base/data.json",
                CliExecutionEnv(
                    workspaceFs = null,
                    httpEnabled = true,
                    httpConfig = CurlConfig(allowPrivateNetwork = true),
                ),
            )
            assertTrue(blockedWrite.isError)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `web cli command supports search fetch image pipes usage tracking and quickjs bridge`() = runTest {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/tools/search") { ex ->
            val resp = """{"results":[{"title":"Rho CLI","url":"https://rho.example/cli","snippet":"Unified shell"}]}""".toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, resp.size.toLong())
            ex.responseBody.use { it.write(resp) }
        }
        server.createContext("/v1/tools/fetch") { ex ->
            val resp = """{"title":"Rho Docs","content":"Line 1\nNeedle: kotlin-shell\nLine 3"}""".toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, resp.size.toLong())
            ex.responseBody.use { it.write(resp) }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val provider = WebProviderConfig("ds", WebProviderKind.DEEPSEEK, "DeepSeek", base, "sk-test")
            val recorded = CopyOnWriteArrayList<Pair<UsageEventKind, String>>()
            val webClient = WebToolClient(OkHttpClient())
            val router = VirtualCliRouter(connectors = emptyList())

            fun env(fetchEnabled: Boolean = true, source: String = UsageEvent.SOURCE_CHAT) = CliExecutionEnv(
                webRuntime = WebCliRuntime(
                    webToolClient = webClient,
                    activeProvider = provider,
                    defaultUserAgent = "TestUA",
                    searchEnabled = true,
                    fetchEnabled = fetchEnabled,
                    imageSearchEnabled = false,
                    usageSource = source,
                    onWebUsageRecorded = { kind, _, src -> recorded.add(kind to src) },
                ),
            )

            // web -h lists only enabled subcommands
            val helpRes = router.execute("web -h", env(fetchEnabled = false))
            assertFalse(helpRes.output, helpRes.isError)
            assertTrue(helpRes.output.contains("web search"))
            assertFalse(helpRes.output.contains("web fetch"))

            // web search --json | jq works
            val searchRes = router.execute("""web search "rho cli" --json | jq -r '.results[0].url'""", env())
            assertFalse(searchRes.output, searchRes.isError)
            assertEquals("https://rho.example/cli\n", searchRes.output)

            // web fetch | rg works
            val fetchRes = router.execute("web fetch https://rho.example/cli | rg Needle", env())
            assertFalse(fetchRes.output, fetchRes.isError)
            assertTrue(fetchRes.output.contains("kotlin-shell"))

            // disabled subcommand rejected
            val deniedFetch = router.execute("web fetch https://rho.example/cli", env(fetchEnabled = false))
            assertTrue(deniedFetch.isError)
            assertEquals(CliErrorCode.PERMISSION_DENIED, deniedFetch.errorCode)

            // QuickJS bridges everything through unified cli()
            val jsRunner = QuickJsRunner()
            val jsRes = jsRunner.execute(
                code = """
                    const r = await cli('web search "rho" --json');
                    if (!r.ok) throw new Error(r.output);
                    const data = JSON.parse(r.output);
                    return data.results[0].title;
                """.trimIndent(),
                bridge = QuickJsBridgeContext(
                    cliExecutor = { cmd -> router.execute(cmd, env(source = UsageEvent.SOURCE_RUN_JS)) },
                ),
            )
            assertFalse(jsRes.output, jsRes.isError)
            assertEquals("Rho CLI", jsRes.output.trim())

            assertTrue(recorded.contains(UsageEventKind.WEB_SEARCH to UsageEvent.SOURCE_CHAT))
            assertTrue(recorded.contains(UsageEventKind.WEB_FETCH to UsageEvent.SOURCE_CHAT))
            assertTrue(recorded.contains(UsageEventKind.WEB_SEARCH to UsageEvent.SOURCE_RUN_JS))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `read write replace and output spill work through VirtualCliRouter`() = runTest {
        val ws = WorkspaceFs(tempFolder.newFolder("ws_agent"))
        val router = VirtualCliRouter(connectors = emptyList())
        val env = CliExecutionEnv(workspaceFs = ws)

        val writeRes = router.execute("write app.txt <<'EOF'\nhello\nworld\nEOF", env)
        assertFalse(writeRes.output, writeRes.isError)

        val repRes = router.execute("replace app.txt world rho", env)
        assertFalse(repRes.output, repRes.isError)

        val readRes = router.execute("read app.txt", env)
        assertFalse(readRes.output, readRes.isError)
        assertTrue(readRes.output.contains("2 | rho"))

        // Dynamic output exceeding 12k spills to /.tmp/
        val bigLines = (1..600).joinToString("\n") { i -> "row-%04d-0123456789abcdefghij".format(i) } + "\n"
        ws.writeText("seed.txt", bigLines)
        val bigRes = router.execute("rg row- seed.txt", env)
        assertFalse(bigRes.output, bigRes.isError)
        assertNotNull(bigRes.spilledPath)
        assertTrue(bigRes.output.contains("Full output saved to /.tmp/out_"))
        assertTrue(bigRes.output.contains("row-0001-"))
        assertTrue(bigRes.output.contains("row-0600-"))
    }
}
