package app.rho.core

import app.rho.core.model.BuiltInToolDefinitions
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.CurlConfig
import app.rho.core.model.ToolCategory
import app.rho.core.model.effectiveEnabledToolsInCategory
import app.rho.core.model.formatToolCategorySummary
import app.rho.core.protocol.CurlRunner
import app.rho.core.protocol.QuickJsBridgeContext
import app.rho.core.protocol.QuickJsRunner
import app.rho.core.protocol.WorkspaceFs
import com.sun.net.httpserver.HttpServer
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress

class CurlRunnerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: HttpServer
    private var port: Int = 0
    private val httpClient = OkHttpClient()

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        port = server.address.port

        server.createContext("/llms.txt") { ex ->
            val ua = ex.requestHeaders.getFirst("User-Agent").orEmpty()
            val accept = ex.requestHeaders.getFirst("Accept").orEmpty()
            val body = "# Example Docs\nUA=$ua\nACCEPT=$accept\nQUERY=${ex.requestURI.rawQuery.orEmpty()}".toByteArray()
            ex.responseHeaders.add("Content-Type", "text/markdown; charset=utf-8")
            ex.responseHeaders.add("X-Test-Header", "rho-ok")
            if (ex.requestMethod == "HEAD") {
                ex.sendResponseHeaders(200, -1)
            } else {
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
        }

        server.createContext("/echo") { ex ->
            val ct = ex.requestHeaders.getFirst("Content-Type").orEmpty()
            val reqBody = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            val resp = "METHOD=${ex.requestMethod}\nCT=$ct\nBODY=$reqBody".toByteArray()
            ex.responseHeaders.add("Content-Type", "text/plain; charset=utf-8")
            ex.sendResponseHeaders(200, resp.size.toLong())
            ex.responseBody.use { it.write(resp) }
        }

        server.createContext("/redirect") { ex ->
            ex.responseHeaders.add("Location", "/llms.txt")
            ex.sendResponseHeaders(302, -1)
            ex.close()
        }

        server.createContext("/redirect-loop") { ex ->
            ex.responseHeaders.add("Location", "/redirect-loop")
            ex.sendResponseHeaders(302, -1)
            ex.close()
        }

        server.createContext("/big-html") { ex ->
            val html = "<html><body>" + "hello world ".repeat(1000) + "</body></html>"
            val bytes = html.toByteArray()
            ex.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }

        server.createContext("/binary") { ex ->
            val bytes = byteArrayOf(0x00, 0x01, 0x02, 0x03)
            ex.responseHeaders.add("Content-Type", "application/octet-stream")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }

        server.createContext("/missing") { ex ->
            val bytes = "not found".toByteArray()
            ex.sendResponseHeaders(404, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }

        server.createContext("/range") { ex ->
            val rangeHeader = ex.requestHeaders.getFirst("Range").orEmpty()
            val full = "0123456789abcdef".toByteArray()
            val body = if (rangeHeader.startsWith("bytes=")) {
                val spec = rangeHeader.removePrefix("bytes=").split('-')
                val start = spec.getOrNull(0)?.toIntOrNull() ?: 0
                val end = spec.getOrNull(1)?.toIntOrNull() ?: (full.size - 1)
                full.copyOfRange(start.coerceIn(0, full.size), (end + 1).coerceIn(0, full.size))
            } else {
                full
            }
            ex.responseHeaders.add("Content-Type", "text/plain; charset=utf-8")
            ex.responseHeaders.add("X-Got-Range", rangeHeader)
            ex.sendResponseHeaders(if (rangeHeader.isNotEmpty()) 206 else 200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }

        server.start()
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    private fun baseUrl(): String = "http://127.0.0.1:$port"

    @Test
    fun parseCommandSupportsCombinedFlagsAndRejectsUnsafeInputs() {
        val parsed = CurlRunner.parseCommand(
            """curl -fsSL -H "Accept: text/markdown" -H "X-Colon: a:b" https://example.com/llms.txt"""
        ).getOrThrow()
        assertTrue(parsed.followRedirects)
        assertTrue(parsed.failOnHttpError)
        assertEquals("https://example.com/llms.txt", parsed.url)
        assertEquals(listOf("Accept" to "text/markdown", "X-Colon" to "a:b"), parsed.headers)

        assertTrue(CurlRunner.parseCommand("-o out.txt https://example.com").isFailure)
        assertTrue(CurlRunner.parseCommand("-d @/etc/passwd https://example.com").isFailure)
        assertTrue(CurlRunner.parseCommand("--json @body.json https://example.com").isFailure)
        assertTrue(CurlRunner.parseCommand("https://example.com | head -n 5").isFailure)
        assertTrue(CurlRunner.parseCommand("https://example.com && echo hi").isFailure)
        assertTrue(CurlRunner.parseCommand("file:///etc/passwd").isFailure)
    }

    @Test
    fun getHeadAndIncludeHeadersWork() = runTest {
        val runner = CurlRunner(httpClient)
        val cfg = CurlConfig(allowPrivateNetwork = true)

        val getRes = runner.execute("""-s -H "Accept: text/markdown" ${baseUrl()}/llms.txt""", cfg, "TestUA/1.0")
        assertFalse(getRes.isError)
        assertEquals(200, getRes.statusCode)
        assertTrue(getRes.output.contains("# Example Docs"))
        assertTrue(getRes.output.contains("UA=TestUA/1.0"))
        assertTrue(getRes.output.contains("ACCEPT=text/markdown"))

        val headRes = runner.execute("""-sI -A CustomUA ${baseUrl()}/llms.txt""", cfg, "TestUA/1.0")
        assertFalse(headRes.isError)
        assertTrue(headRes.output.contains("X-Test-Header: rho-ok", ignoreCase = true))
        assertFalse(headRes.output.contains("# Example Docs"))

        val includeRes = runner.execute("""-i ${baseUrl()}/llms.txt""", cfg, "TestUA/1.0")
        assertFalse(includeRes.isError)
        assertTrue(includeRes.output.contains("X-Test-Header: rho-ok", ignoreCase = true))
        assertTrue(includeRes.output.contains("# Example Docs"))
    }

    @Test
    fun writeMethodsBlockedByDefaultAndAllowedWhenConfigured() = runTest {
        val runner = CurlRunner(httpClient)

        val blocked = runner.execute(
            """--json '{"hello":"world"}' ${baseUrl()}/echo""",
            CurlConfig(allowPrivateNetwork = true, allowWriteMethods = false),
        )
        assertTrue(blocked.isError)
        assertEquals("PERMISSION_DENIED", blocked.errorCode)

        val getWithData = runner.execute(
            """-G -d a=1 --data-urlencode "b=hi there" ${baseUrl()}/llms.txt""",
            CurlConfig(allowPrivateNetwork = true, allowWriteMethods = false),
        )
        assertFalse(getWithData.isError)
        assertTrue(getWithData.output.contains("QUERY=a=1&b=hi+there"))

        val allowed = runner.execute(
            """--json '{"hello":"world"}' ${baseUrl()}/echo""",
            CurlConfig(allowPrivateNetwork = true, allowWriteMethods = true),
        )
        assertFalse(allowed.isError)
        assertTrue(allowed.output.contains("METHOD=POST"))
        assertTrue(allowed.output.contains("CT=application/json"))
        assertTrue(allowed.output.contains("""{"hello":"world"}"""))
    }

    @Test
    fun redirectsDisabledByDefaultAndFollowedWithFlagAndCapped() = runTest {
        val runner = CurlRunner(httpClient)
        val cfg = CurlConfig(allowPrivateNetwork = true, maxRedirects = 2)

        val noFollow = runner.execute("${baseUrl()}/redirect", cfg)
        assertFalse(noFollow.isError)
        assertEquals(302, noFollow.statusCode)
        assertTrue(noFollow.output.contains("Location: /llms.txt"))
        assertTrue(noFollow.output.contains("-L"))

        val followed = runner.execute("-L ${baseUrl()}/redirect", cfg)
        assertFalse(followed.isError)
        assertEquals(200, followed.statusCode)
        assertTrue(followed.output.contains("# Example Docs"))

        val loop = runner.execute("-L ${baseUrl()}/redirect-loop", cfg)
        assertTrue(loop.isError)
        assertEquals("TOO_MANY_REDIRECTS", loop.errorCode)
    }

    @Test
    fun privateNetworkBlockedByDefault() = runTest {
        val runner = CurlRunner(httpClient)

        val direct = runner.execute("${baseUrl()}/llms.txt", CurlConfig(allowPrivateNetwork = false))
        assertTrue(direct.isError)
        assertEquals("PRIVATE_NETWORK_BLOCKED", direct.errorCode)

        val localhost = runner.execute("http://localhost:$port/llms.txt", CurlConfig(allowPrivateNetwork = false))
        assertTrue(localhost.isError)
        assertEquals("PRIVATE_NETWORK_BLOCKED", localhost.errorCode)

        listOf(
            "127.0.0.1",
            "10.0.0.5",
            "172.16.2.1",
            "192.168.1.10",
            "169.254.169.254",
            "100.64.0.1",
            "::1",
            "fc00::1",
            "::ffff:127.0.0.1",
        ).forEach { ip ->
            assertTrue("Expected blocked: $ip", CurlRunner.isPrivateOrLocalAddress(InetAddress.getByName(ip)))
        }
        assertFalse(CurlRunner.isPrivateOrLocalAddress(InetAddress.getByName("1.1.1.1")))
    }

    @Test
    fun truncationHtmlHintBinaryAndFailFlag() = runTest {
        val runner = CurlRunner(httpClient)
        val cfg = CurlConfig(allowPrivateNetwork = true, maxResponseKb = 4)

        val truncated = runner.execute("${baseUrl()}/big-html", cfg)
        assertFalse(truncated.isError)
        assertTrue(truncated.truncated)
        assertTrue(truncated.output.contains("Truncated"))
        assertTrue(truncated.output.contains("/llms.txt"))
        assertFalse(truncated.output.contains("web_fetch"))

        val piped = runner.execute("${baseUrl()}/llms.txt | head", cfg)
        assertTrue(piped.isError)
        assertEquals("UNSUPPORTED", piped.errorCode)
        assertFalse(piped.output.contains("run_js"))

        val binary = runner.execute("${baseUrl()}/binary", cfg)
        assertFalse(binary.isError)
        assertTrue(binary.output.contains("Binary response skipped"))

        val notFound = runner.execute("${baseUrl()}/missing", cfg)
        assertFalse(notFound.isError)
        assertEquals(404, notFound.statusCode)
        assertTrue(notFound.output.contains("[HTTP 404"))

        val failNotFound = runner.execute("-f ${baseUrl()}/missing", cfg)
        assertTrue(failNotFound.isError)
        assertEquals("HTTP_404", failNotFound.errorCode)
    }

    @Test
    fun toolDefinitionsAndQuickJsBridgeWorkWithoutWebProvider() = runTest {
        val defs = BuiltInToolDefinitions.forEnabledTools(
            enabledTools = setOf(BuiltInToolId.CURL, BuiltInToolId.RUN_JS),
            activeProvider = null,
            curlConfig = CurlConfig(allowWriteMethods = false),
        )
        assertEquals(listOf("curl", "run_js"), defs.map { it.name })
        val runJsDesc = defs.first { it.name == "run_js" }.description
        assertTrue(runJsDesc.contains("Bridged APIs"))
        assertTrue(runJsDesc.contains("await curl(command)"))
        assertFalse(runJsDesc.contains("See system prompt"))
        val curlPrompt = CurlRunner.buildSystemPromptSection()
        assertFalse(curlPrompt.contains("web_fetch"))
        assertFalse(curlPrompt.contains("run_js"))
        assertFalse(curlPrompt.contains("Prefer"))
        assertEquals(
            listOf(BuiltInToolId.CURL),
            effectiveEnabledToolsInCategory(ToolCategory.NETWORK, setOf(BuiltInToolId.CURL), null),
        )
        assertTrue(
            formatToolCategorySummary(ToolCategory.NETWORK, setOf(BuiltInToolId.CURL), null, false).startsWith("已启用")
        )

        val curlRunner = CurlRunner(httpClient)
        val jsRunner = QuickJsRunner()
        val bridge = QuickJsBridgeContext(
            curlExecutor = { cmd -> curlRunner.execute(cmd, CurlConfig(allowPrivateNetwork = true)) },
            curlEnabled = true,
        )
        val res = jsRunner.execute(
            code = """
                const r = await curl("-s ${baseUrl()}/llms.txt");
                return { ok: r.ok, status: r.statusCode, firstLine: r.output.split("\n")[0] };
            """.trimIndent(),
            bridge = bridge,
        )
        assertFalse(res.output, res.isError)
        assertTrue(res.output.contains("\"status\": 200"))
        assertTrue(res.output.contains("# Example Docs"))

        val denied = jsRunner.execute(
            code = """return await curl("${baseUrl()}/llms.txt");""",
            bridge = QuickJsBridgeContext(curlEnabled = false),
        )
        assertFalse(denied.isError)
        assertTrue(denied.output.contains("PERMISSION_DENIED"))
        assertNotNull(CurlRunner.buildHelpText())
    }

    @Test
    fun rangeFlagAndStreamingWorkspaceDownloadLimitWork() = runTest {
        val runner = CurlRunner(httpClient)
        val cfg = CurlConfig(allowPrivateNetwork = true)

        val r1 = runner.execute("-i -r 0-4 ${baseUrl()}/range", cfg)
        assertFalse(r1.output, r1.isError)
        assertEquals(206, r1.statusCode)
        assertTrue(r1.output.contains("X-Got-Range: bytes=0-4", ignoreCase = true))
        assertTrue(r1.output.endsWith("01234"))

        val r2 = runner.execute("-i --range 5-9 ${baseUrl()}/range", cfg)
        assertFalse(r2.output, r2.isError)
        assertTrue(r2.output.contains("X-Got-Range: bytes=5-9", ignoreCase = true))
        assertTrue(r2.output.endsWith("56789"))

        val r3 = runner.execute("-i -r2-3 ${baseUrl()}/range", cfg)
        assertFalse(r3.output, r3.isError)
        assertTrue(r3.output.contains("X-Got-Range: bytes=2-3", ignoreCase = true))
        assertTrue(r3.output.endsWith("23"))

        // Explicit -H Range overrides -r
        val rOverride = runner.execute("""-i -r 0-1 -H "Range: bytes=10-12" ${baseUrl()}/range""", cfg)
        assertFalse(rOverride.output, rOverride.isError)
        assertTrue(rOverride.output.contains("X-Got-Range: bytes=10-12", ignoreCase = true))
        assertTrue(rOverride.output.endsWith("abc"))

        val wsDir = tempFolder.newFolder("ws_curl")
        val smallWs = WorkspaceFs(rootDir = wsDir, maxSingleWriteBytes = 8L, maxTotalBytes = 1024L)
        val okDownload = runner.execute("-r 0-7 -o part.bin ${baseUrl()}/range", cfg, workspaceFs = smallWs)
        assertFalse(okDownload.output, okDownload.isError)
        assertEquals("01234567", smallWs.readText("part.bin"))

        val tooLarge = runner.execute("-o full.bin ${baseUrl()}/range", cfg, workspaceFs = smallWs)
        assertTrue(tooLarge.isError)
        assertEquals("RESPONSE_TOO_LARGE", tooLarge.errorCode)
        assertFalse(smallWs.resolve("full.bin").exists())
        assertTrue(wsDir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
        assertTrue(CurlRunner.buildHelpText(workspaceEnabled = true).contains("-r/--range"))
    }
}
