package app.rho.core

import app.rho.core.model.ConnectorCacheStats
import app.rho.core.model.ConnectorId
import app.rho.core.model.ConnectorPermission
import app.rho.core.protocol.cli.CachedCliEntry
import app.rho.core.protocol.cli.CliErrorCode
import app.rho.core.protocol.cli.CliResult
import app.rho.core.protocol.cli.ConnectorCachePolicy
import app.rho.core.protocol.cli.ConnectorCommandCache
import app.rho.core.protocol.cli.ConnectorExecutionContext
import app.rho.core.protocol.cli.VirtualCliConnector
import app.rho.core.protocol.cli.VirtualCliRouter
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VirtualShellTest {

    private class InMemoryCache : ConnectorCommandCache {
        private val store = LinkedHashMap<String, CachedCliEntry>()
        override suspend fun get(key: String, nowMs: Long): CachedCliEntry? =
            store[key]?.takeIf { it.expiresAtMs > nowMs }
        override suspend fun put(key: String, connectorId: ConnectorId, entry: CachedCliEntry, nowMs: Long) {
            store[key] = entry
        }
        override suspend fun invalidateConnector(connectorId: ConnectorId) {
            store.keys.removeAll { it.startsWith("${connectorId.commandName}|") }
        }
        override suspend fun clear() = store.clear()
        override fun statsSnapshot(): ConnectorCacheStats = ConnectorCacheStats(entryCount = store.size)
    }

    private class FakeConnector(
        override val id: ConnectorId = ConnectorId.BILIBILI,
        private val handler: (List<String>) -> CliResult,
    ) : VirtualCliConnector {
        var invocations: Int = 0
        val receivedArgs: MutableList<List<String>> = mutableListOf()
        override val permissions: List<ConnectorPermission> = emptyList()
        override fun quickPrompt(context: ConnectorExecutionContext): String = "Fake connector for tests."
        override fun resolveCachePolicy(args: List<String>, context: ConnectorExecutionContext): ConnectorCachePolicy? =
            if (args.firstOrNull() == "cached") ConnectorCachePolicy("cached:${args.joinToString(",")}", ttlMs = 60_000L) else null

        override suspend fun execute(args: List<String>, context: ConnectorExecutionContext): CliResult {
            invocations++
            receivedArgs.add(args)
            return handler(args)
        }
    }

    private fun testContext() = ConnectorExecutionContext(
        isLoggedIn = true,
        grantedPermissions = emptySet(),
        defaultUserAgent = "TestUA/1.0",
        cookieProvider = { null },
    )

    private fun routerWith(
        connector: FakeConnector,
        cache: ConnectorCommandCache? = null,
    ): VirtualCliRouter = VirtualCliRouter(listOf(connector), commandCache = cache)

    @Test
    fun chainingAndLogicalOperatorsWork() = runTest {
        val fake = FakeConnector { args ->
            when (args.firstOrNull()) {
                "ok" -> CliResult.ok("OK:${args.drop(1).joinToString(",")}")
                "fail" -> CliResult.error(CliErrorCode.AUTH_REQUIRED, "Please sign in")
                else -> CliResult.ok("OTHER")
            }
        }
        val router = routerWith(fake)
        val enabled = setOf(ConnectorId.BILIBILI)

        // Semicolon executes both and combines output.
        val seq = router.execute("bili ok one; bili ok two", enabled) { testContext() }
        assertFalse(seq.output, seq.isError)
        assertEquals("OK:one\nOK:two", seq.output)
        assertEquals(2, fake.invocations)

        // Multiline with comments and line continuation; `#` inside arg is preserved.
        val multi = router.execute(
            """
            # first command
            bili ok \
              alpha#1
            bili ok beta # inline comment
            """.trimIndent(),
            enabled,
        ) { testContext() }
        assertFalse(multi.output, multi.isError)
        assertEquals("OK:alpha#1\nOK:beta", multi.output)

        // && short-circuits on failure and preserves error code.
        val andFail = router.execute("bili fail && bili ok skipped", enabled) { testContext() }
        assertTrue(andFail.isError)
        assertEquals(CliErrorCode.AUTH_REQUIRED, andFail.errorCode)
        assertFalse(andFail.output.contains("skipped"))

        // || recovers cleanly on failure.
        val orRecover = router.execute("bili fail || echo recovered", enabled) { testContext() }
        assertFalse(orRecover.output, orRecover.isError)
        assertEquals("recovered\n", orRecover.output)

        // Negation with `!` flips exit code.
        val negated = router.execute("! false && echo yes", enabled) { testContext() }
        assertFalse(negated.output, negated.isError)
        assertEquals("yes\n", negated.output)
    }

    @Test
    fun pipelinePropagatesConnectorErrorsAndHandlesFilterExitCodes() = runTest {
        val fake = FakeConnector { args ->
            when (args.firstOrNull()) {
                "list" -> CliResult.ok("apple\nbanana\napricot\ncherry\n")
                "fail" -> CliResult.error(CliErrorCode.PERMISSION_DENIED, "Permission disabled")
                else -> CliResult.ok("")
            }
        }
        val router = routerWith(fake)
        val enabled = setOf(ConnectorId.BILIBILI)

        // Pipe into rg + head works.
        val piped = router.execute("bili list | rg -i '^a' | head -n 1", enabled) { testContext() }
        assertFalse(piped.output, piped.isError)
        assertEquals("apple\n", piped.output)

        // Upstream connector error must NOT be masked by `| head -n 5`.
        val masked = router.execute("bili fail | head -n 5", enabled) { testContext() }
        assertTrue(masked.isError)
        assertEquals(CliErrorCode.PERMISSION_DENIED, masked.errorCode)
        assertTrue(masked.output.contains("PERMISSION_DENIED"))

        // rg no-match returns non-zero so `|| echo` fallback runs.
        val noMatch = router.execute("bili list | rg zzz || echo 'no match'", enabled) { testContext() }
        assertFalse(noMatch.output, noMatch.isError)
        assertEquals("no match\n", noMatch.output)

        // Standalone rg no-match does not report INVALID_ARGS or error status, while preserving exit status 1 in `$?`.
        val bareNoMatch = router.execute("bili list | rg zzz", enabled) { testContext() }
        assertFalse(bareNoMatch.output, bareNoMatch.isError)
        assertEquals("(no output; exit status 1)", bareNoMatch.output)

        val countMatch = router.execute("bili list | rg -c '^a'", enabled) { testContext() }
        assertFalse(countMatch.output, countMatch.isError)
        assertEquals("2\n", countMatch.output)

        val countNoMatch = router.execute("bili list | rg -c zzz", enabled) { testContext() }
        assertFalse(countNoMatch.output, countNoMatch.isError)
        assertEquals("(no output; exit status 1)", countNoMatch.output)

        val badRegex = router.execute("bili list | rg '['", enabled) { testContext() }
        assertTrue(badRegex.isError)
        assertEquals(CliErrorCode.INVALID_ARGS, badRegex.errorCode)
    }

    @Test
    fun variablesAndCommandSubstitutionChainConnectorCalls() = runTest {
        val fake = FakeConnector { args ->
            when (args.firstOrNull()) {
                "search" -> CliResult.ok("""{"items":[{"bvid":"BV1abc","title":"Hello World"},{"bvid":"BV2xyz","title":"Second"}]}""")
                "detail" -> CliResult.ok("DETAIL:${args.getOrNull(1)}")
                else -> CliResult.ok("")
            }
        }
        val router = routerWith(fake)
        val enabled = setOf(ConnectorId.BILIBILI)

        val script = """
            ID=${'$'}(bili search --json | jq -r '.items[0].bvid')
            bili detail "${'$'}ID"
            echo "len=${'$'}{#ID} fallback=${'$'}{UNSET:-default} status=${'$'}?"
        """.trimIndent()
        val res = router.execute(script, enabled) { testContext() }
        assertFalse(res.output, res.isError)
        assertEquals("DETAIL:BV1abc\nlen=6 fallback=default status=0\n", res.output)

        // Nested command substitution and backticks.
        val nested = router.execute("""echo "${'$'}(echo "${'$'}(echo nested)")" `echo ok`""", enabled) { testContext() }
        assertFalse(nested.output, nested.isError)
        assertEquals("nested ok\n", nested.output)

        // Single quotes stay literal; double quotes preserve whitespace while expanding variables.
        val quoting = router.execute("""A="hello   world"; echo '${'$'}A'; echo "${'$'}A"""", enabled) { testContext() }
        assertFalse(quoting.output, quoting.isError)
        assertEquals("\$A\nhello   world\n", quoting.output)
    }

    @Test
    fun builtinTextFiltersWorkEndToEnd() = runTest {
        val router = routerWith(FakeConnector { CliResult.ok("") })
        val enabled = setOf(ConnectorId.BILIBILI)

        // rg -n -i -m
        val grepRes = router.execute(
            """printf "alpha\nBeta\ngamma\nbeta2\n" | rg -in -m 1 beta""",
            enabled,
        ) { testContext() }
        assertFalse(grepRes.output, grepRes.isError)
        assertEquals("2:Beta\n", grepRes.output)

        // rg -c -v
        val grepCount = router.execute("""printf "a1\nb2\na3\n" | rg -vc '^a'""", enabled) { testContext() }
        assertEquals("1\n", grepCount.output)

        // head & tail (+N and -N)
        val headTail = router.execute("""printf "1\n2\n3\n4\n5\n" | tail -n +2 | head -n 2""", enabled) { testContext() }
        assertEquals("2\n3\n", headTail.output)

        // wc
        val wc = router.execute("""printf "one two\nthree\n" | wc -l -w""", enabled) { testContext() }
        assertEquals("2 3\n", wc.output)

        // sort + uniq
        val sortUniq = router.execute(
            """printf "b:10\na:2\nb:10\nc:1\n" | sort -t: -k2,2n | uniq -c""",
            enabled,
        ) { testContext() }
        assertFalse(sortUniq.output, sortUniq.isError)
        assertTrue(sortUniq.output.contains("1 c:1"))
        assertTrue(sortUniq.output.contains("2 b:10"))

        // cut + tr
        val cutTr = router.execute(
            """printf "foo,bar,baz\n1,2,3\n" | cut -d, -f1,3 | tr '[:lower:],' '[:upper:]:'""",
            enabled,
        ) { testContext() }
        assertFalse(cutTr.output, cutTr.isError)
        assertEquals("FOO:BAZ\n1:3\n", cutTr.output)

        // sd substitute with capture group
        val sdSub = router.execute(
            """echo "url=https://a.com/x" | sd 'https://([^/]+)/' 'host=${'$'}1/'""",
            enabled,
        ) { testContext() }
        assertFalse(sdSub.output, sdSub.isError)
        assertEquals("url=host=a.com/x\n", sdSub.output)

        // Here-string <<< + harmless redirections 2>&1 / 2>/dev/null / >/dev/null
        val redir = router.execute(
            """rg -o '[0-9]+' <<< "BV12345" 2>&1; echo hidden >/dev/null""",
            enabled,
        ) { testContext() }
        assertFalse(redir.output, redir.isError)
        assertEquals("12345\n", redir.output)
    }

    @Test
    fun jqSubsetCoversCommonJsonQueries() = runTest {
        val sampleJson = """{"total":3,"items":[{"id":1,"name":"Alpha","score":90,"tags":["a","b"]},{"id":2,"name":"Beta","score":60,"tags":["c"]},{"id":3,"name":"Gamma","score":80,"tags":["a"]}]}"""
        val fake = FakeConnector { CliResult.ok(sampleJson) }
        val router = routerWith(fake)
        val enabled = setOf(ConnectorId.BILIBILI)

        // map + select + sort_by + reverse + object construction
        val q1 = router.execute(
            """bili data | jq -c '.items | map(select(.score >= 80)) | sort_by(.score) | reverse | map({name, score})'""",
            enabled,
        ) { testContext() }
        assertFalse(q1.output, q1.isError)
        assertEquals("""[{"name":"Alpha","score":90},{"name":"Gamma","score":80}]""" + "\n", q1.output)

        // String interpolation + -r + join
        val q2 = router.execute(
            """bili data | jq -r '.items[] | "\(.id):\(.name)[\(.tags | join(","))]"'""",
            enabled,
        ) { testContext() }
        assertFalse(q2.output, q2.isError)
        assertEquals("1:Alpha[a,b]\n2:Beta[c]\n3:Gamma[a]\n", q2.output)

        // Alternative operator `//`, length, keys, slice, --arg, if/then/else
        val q3 = router.execute(
            """bili data | jq -r --arg tag "a" '(.missing // .total | tostring), (.items[:2] | length | tostring), (.items[0] | if (.tags | contains([${'$'}tag])) then "has-a" else "no" end)'""",
            enabled,
        ) { testContext() }
        assertFalse(q3.output, q3.isError)
        assertEquals("3\n2\nhas-a\n", q3.output)

        // NDJSON slurp `-s`
        val q4 = router.execute(
            """printf '{"v":1}\n{"v":2}\n{"v":3}\n' | jq -s 'map(.v) | add'""",
            enabled,
        ) { testContext() }
        assertFalse(q4.output, q4.isError)
        assertEquals("6\n", q4.output)
    }

    @Test
    fun sandboxRejectsUnsafeSyntaxFilesAndExcessiveConnectorCalls() = runTest {
        val fake = FakeConnector { CliResult.ok("ok") }
        val router = routerWith(fake)
        val enabled = setOf(ConnectorId.BILIBILI)

        // File redirection rejected when workspace is disabled
        val writeRedir = router.execute("echo hi > /tmp/out.txt", enabled) { testContext() }
        assertTrue(writeRedir.isError)
        assertTrue(writeRedir.output.contains("workspace", ignoreCase = true))

        // File operand to built-ins rejected when workspace is disabled
        val catFile = router.execute("cat /etc/passwd", enabled) { testContext() }
        assertTrue(catFile.isError)
        assertTrue(catFile.output.contains("workspace", ignoreCase = true))

        // Control-flow keywords rejected with clear English message (never mentioning other tools)
        val forLoop = router.execute("for x in a b; do echo \$x; done", enabled) { testContext() }
        assertTrue(forLoop.isError)
        assertFalse(forLoop.output.contains("run_js"))

        // Background `&` and subshell `(...)` rejected
        assertTrue(router.execute("echo a &", enabled) { testContext() }.isError)
        assertTrue(router.execute("(echo a)", enabled) { testContext() }.isError)

        // Max connector invocation budget enforced (10 calls max)
        val elevenCalls = (1..11).joinToString("; ") { "bili call$it" }
        val overBudget = router.execute(elevenCalls, enabled) { testContext() }
        assertTrue(overBudget.isError)
        assertTrue(overBudget.output.contains("maximum connector invocations"))
        assertEquals(10, fake.invocations)
    }

    @Test
    fun connectorCacheStillWorksInsidePipelinesAndChains() = runTest {
        val cache = InMemoryCache()
        val fake = FakeConnector { args -> CliResult.ok("item-1\nitem-2\n${args.joinToString("-")}") }
        val router = routerWith(fake, cache = cache)
        val enabled = setOf(ConnectorId.BILIBILI)

        val first = router.execute("bili cached a | head -n 1", enabled) { testContext() }
        assertFalse(first.output, first.isError)
        assertEquals("item-1\n", first.output)
        assertEquals(1, fake.invocations)

        val second = router.execute("bili cached a | tail -n 1", enabled) { testContext() }
        assertFalse(second.output, second.isError)
        assertEquals("cached-a\n", second.output)
        assertTrue(second.fromCache)
        assertEquals(1, fake.invocations)
    }

    @Test
    fun timeoutCommandWorksAndIsAdvertisedInSystemPrompt() = runTest {
        val fake = FakeConnector { args -> CliResult.ok("fast:${args.joinToString("-")}") }
        val router = routerWith(fake)
        val enabled = setOf(ConnectorId.BILIBILI)

        val promptWithWs = router.buildSystemPromptSection(
            enabledConnectors = enabled,
            workspaceEnabled = true,
            contextFor = { testContext() },
        )
        assertTrue(promptWithWs.contains("`timeout`"))

        val promptNoWs = router.buildSystemPromptSection(
            enabledConnectors = enabled,
            workspaceEnabled = false,
            contextFor = { testContext() },
        )
        assertTrue(promptNoWs.contains("`timeout`"))

        val res = router.execute("timeout 5 bili ok", enabled) { testContext() }
        assertFalse(res.output, res.isError)
        assertEquals("fast:ok", res.output)
    }

    @Test
    fun timeoutCancelsBlockedConnectorHttpRequestPromptly() = kotlinx.coroutines.runBlocking {
        val releaseServer = java.util.concurrent.CountDownLatch(1)
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            releaseServer.await(5, java.util.concurrent.TimeUnit.SECONDS)
            try {
                val body = """{"code":0,"data":{}}""".toByteArray()
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            } catch (_: Exception) {
            }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val biliClient = app.rho.core.protocol.connectors.bili.BiliApiClient(
                httpClient = okhttp3.OkHttpClient(),
                apiBaseUrl = base,
            )
            val connector = object : VirtualCliConnector {
                override val id: ConnectorId = ConnectorId.BILIBILI
                override val permissions: List<ConnectorPermission> = emptyList()
                override fun quickPrompt(context: ConnectorExecutionContext): String = "Test Bili connector."
                override suspend fun execute(args: List<String>, context: ConnectorExecutionContext): CliResult {
                    val res = biliClient.getPopularVideos(page = 1, limit = 5, cookie = null, userAgent = context.defaultUserAgent)
                    return res.fold(
                        onSuccess = { CliResult.ok("count=${it.size}") },
                        onFailure = { CliResult.error(CliErrorCode.UPSTREAM_ERROR, it.message ?: "failed") },
                    )
                }
            }
            val router = VirtualCliRouter(listOf(connector))
            val start = System.nanoTime()
            val out = router.execute("timeout 150ms bili popular", setOf(ConnectorId.BILIBILI)) { testContext() }
            val elapsedMs = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
            assertTrue("Expected timeout error, got: ${out.output}", out.isError)
            assertTrue("Expected timeout message, got: ${out.output}", out.output.contains("timed out"))
            assertTrue("Expected prompt cancellation (<2000ms), took ${elapsedMs}ms", elapsedMs < 2_000L)
        } finally {
            releaseServer.countDown()
            server.stop(0)
        }
    }
}
