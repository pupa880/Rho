package app.rho.core

import app.rho.core.data.PersistentConnectorCache
import app.rho.core.model.ConnectorId
import app.rho.core.model.ConnectorPermission
import app.rho.core.model.DEFAULT_CONNECTOR_CACHE_MAX_BYTES
import app.rho.core.model.formatCacheBytes
import app.rho.core.protocol.connectors.bili.BiliApiClient
import app.rho.core.protocol.connectors.bili.BiliConnector
import app.rho.core.protocol.cli.CachedCliEntry
import app.rho.core.protocol.cli.CliErrorCode
import app.rho.core.protocol.cli.CliResult
import app.rho.core.protocol.cli.ConnectorCachePolicy
import app.rho.core.protocol.cli.ConnectorExecutionContext
import app.rho.core.protocol.connectors.douban.DoubanApiClient
import app.rho.core.protocol.connectors.douban.DoubanConnector
import app.rho.core.protocol.connectors.hupu.HupuApiClient
import app.rho.core.protocol.connectors.hupu.HupuConnector
import app.rho.core.protocol.cli.VirtualCliConnector
import app.rho.core.protocol.cli.VirtualCliRouter
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ConnectorCacheTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeConnector(
        override val id: ConnectorId = ConnectorId.BILIBILI,
        private val policyResolver: (List<String>, ConnectorExecutionContext) -> ConnectorCachePolicy?,
        private val handler: (List<String>, ConnectorExecutionContext) -> CliResult,
    ) : VirtualCliConnector {
        var executions: Int = 0
            private set
        var lastArgs: List<String> = emptyList()
            private set

        override val permissions: List<ConnectorPermission> = emptyList()

        override fun quickPrompt(context: ConnectorExecutionContext): String = "fake"

        override fun resolveCachePolicy(
            args: List<String>,
            context: ConnectorExecutionContext,
        ): ConnectorCachePolicy? = policyResolver(args, context)

        override suspend fun execute(args: List<String>, context: ConnectorExecutionContext): CliResult {
            executions++
            lastArgs = args
            return handler(args, context)
        }
    }

    @Test
    fun persistentCacheSurvivesRestartAndEvictsOldestAtCapacity() = runTest {
        val dir = tempFolder.newFolder("cache_lru")
        var now = 1_000L

        // Each payload JSON with 160-char output is ~195 bytes on disk; cap at 460 bytes fits 2 entries, not 3.
        val cache1 = PersistentConnectorCache(cacheDir = dir, maxBytes = 460L)
        val payloadA = "A".repeat(160)
        val payloadB = "B".repeat(160)
        val payloadC = "C".repeat(160)

        cache1.put("k1", ConnectorId.BILIBILI, CachedCliEntry(payloadA, "A", now, now + 60_000L), nowMs = now)
        now += 100L
        cache1.put("k2", ConnectorId.BILIBILI, CachedCliEntry(payloadB, "B", now, now + 60_000L), nowMs = now)

        assertEquals(2, cache1.statsSnapshot().entryCount)
        assertTrue(cache1.statsSnapshot().totalBytes <= 460L)

        // Touch k1 so k2 becomes the oldest / least-recently-used entry.
        now += 100L
        val hitA = cache1.get("k1", nowMs = now)
        assertNotNull(hitA)
        assertEquals(payloadA, hitA?.output)

        // Writing k3 exceeds maxBytes -> k2 (oldest) must be evicted while k1 and k3 remain.
        now += 100L
        cache1.put("k3", ConnectorId.BILIBILI, CachedCliEntry(payloadC, "C", now, now + 60_000L), nowMs = now)
        assertTrue(cache1.statsSnapshot().totalBytes <= 460L)
        assertNull(cache1.get("k2", nowMs = now))
        assertEquals(payloadA, cache1.get("k1", nowMs = now)?.output)
        assertEquals(payloadC, cache1.get("k3", nowMs = now)?.output)

        // Simulate app restart with a fresh cache instance pointing at the same directory.
        val cache2 = PersistentConnectorCache(cacheDir = dir, maxBytes = 460L)
        val statsAfterRestart = cache2.refreshStats(nowMs = now)
        assertEquals(2, statsAfterRestart.entryCount)
        assertEquals(payloadA, cache2.get("k1", nowMs = now)?.output)
        assertEquals(payloadC, cache2.get("k3", nowMs = now)?.output)
        assertNull(cache2.get("k2", nowMs = now))

        // Advance past TTL -> entries expire and clear out.
        val afterExpiry = now + 120_000L
        assertNull(cache2.get("k1", nowMs = afterExpiry))
        assertEquals(0, cache2.refreshStats(nowMs = afterExpiry).entryCount)
    }

    @Test
    fun routerCachesHitsRespectsToggleBypassErrorsPermissionsAndAccountScope() = runTest {
        val dir = tempFolder.newFolder("router_cache")
        val cache = PersistentConnectorCache(cacheDir = dir)
        var now = 10_000L
        var cacheEnabled = true
        var shouldFail = false
        var granted = setOf(BiliConnector.PERM_VIDEO_INFO)
        var accountScope = "anon"

        val realBili = BiliConnector(BiliApiClient(OkHttpClient()))
        val fakeBili = FakeConnector(
            id = ConnectorId.BILIBILI,
            policyResolver = { args, ctx -> realBili.resolveCachePolicy(args, ctx) },
            handler = { args, ctx ->
                if (!ctx.hasPermission(BiliConnector.PERM_VIDEO_INFO)) {
                    CliResult.error(CliErrorCode.PERMISSION_DENIED, "denied")
                } else if (shouldFail) {
                    CliResult.error(CliErrorCode.UPSTREAM_ERROR, "transient network failure")
                } else {
                    CliResult.ok("video:${args.joinToString(" ")}:v${now}")
                }
            },
        )
        val router = VirtualCliRouter(
            connectors = listOf(fakeBili),
            commandCache = cache,
            cacheEnabledProvider = { cacheEnabled },
            nowProvider = { now },
        )
        val ctxProvider: (ConnectorId) -> ConnectorExecutionContext = {
            ConnectorExecutionContext(
                isLoggedIn = accountScope != "anon",
                grantedPermissions = granted,
                defaultUserAgent = "TestUA",
                cookieProvider = { null },
                accountScope = accountScope,
            )
        }

        // First call executes and caches.
        val r1 = router.execute("bili video info BV1xx411c7mD", setOf(ConnectorId.BILIBILI), ctxProvider)
        assertFalse(r1.isError)
        assertFalse(r1.fromCache)
        assertEquals(1, fakeBili.executions)

        // Equivalent URL form normalizes to same canonical key -> cache hit.
        now += 5_000L
        val r2 = router.execute(
            "bili video info https://www.bilibili.com/video/BV1xx411c7mD/?spm_id_from=333",
            setOf(ConnectorId.BILIBILI),
            ctxProvider,
        )
        assertFalse(r2.isError)
        assertTrue(r2.fromCache)
        assertEquals(r1.output, r2.output)
        assertEquals(1, fakeBili.executions)

        // --no-cache bypasses cache and overwrites cached result with fresh output.
        now += 5_000L
        val r3 = router.execute("bili video info BV1xx411c7mD --no-cache", setOf(ConnectorId.BILIBILI), ctxProvider)
        assertFalse(r3.fromCache)
        assertEquals(2, fakeBili.executions)
        assertTrue(r3.output.contains("v20000"))

        val r4 = router.execute("bili video info BV1xx411c7mD", setOf(ConnectorId.BILIBILI), ctxProvider)
        assertTrue(r4.fromCache)
        assertEquals(r3.output, r4.output)
        assertEquals(2, fakeBili.executions)

        // Revoking permission must NOT serve stale cached data.
        granted = emptySet()
        val denied = router.execute("bili video info BV1xx411c7mD", setOf(ConnectorId.BILIBILI), ctxProvider)
        assertTrue(denied.isError)
        assertEquals(CliErrorCode.PERMISSION_DENIED, denied.errorCode)
        assertFalse(denied.fromCache)
        granted = setOf(BiliConnector.PERM_VIDEO_INFO)

        // Disabling cache toggle skips cache hits.
        cacheEnabled = false
        now += 5_000L
        val uncached = router.execute("bili video info BV1xx411c7mD", setOf(ConnectorId.BILIBILI), ctxProvider)
        assertFalse(uncached.fromCache)
        assertEquals(4, fakeBili.executions)
        cacheEnabled = true

        // Errors must never be cached.
        shouldFail = true
        val errRes = router.execute("bili video info BV1yy411c7mD", setOf(ConnectorId.BILIBILI), ctxProvider)
        assertTrue(errRes.isError)
        shouldFail = false
        val okAfterErr = router.execute("bili video info BV1yy411c7mD", setOf(ConnectorId.BILIBILI), ctxProvider)
        assertFalse(okAfterErr.isError)
        assertFalse(okAfterErr.fromCache)

        // Manual clear empties both memory and disk stats.
        cache.clear()
        assertEquals(0, cache.statsSnapshot().entryCount)
        assertEquals(0L, cache.statsSnapshot().totalBytes)
    }

    @Test
    fun connectorPoliciesExcludeDynamicFeedsAndMcpRefreshFlagPreserved() = runTest {
        val bili = BiliConnector(BiliApiClient(OkHttpClient()))
        val douban = DoubanConnector(DoubanApiClient(OkHttpClient()))
        val hupu = HupuConnector(HupuApiClient(OkHttpClient()))
        val fullCtx = ConnectorExecutionContext(
            isLoggedIn = true,
            grantedPermissions = (bili.permissions + douban.permissions + hupu.permissions).map { it.id }.toSet(),
            defaultUserAgent = "TestUA",
            cookieProvider = { "cookie" },
            accountScope = "auth:user1",
        )

        // Dynamic / real-time commands must not be cached.
        assertNull(bili.resolveCachePolicy(listOf("recommend"), fullCtx))
        assertNull(bili.resolveCachePolicy(listOf("me", "history"), fullCtx))
        assertNull(hupu.resolveCachePolicy(listOf("home"), fullCtx))

        // Equivalent flags normalize to identical canonical keys.
        val b1 = bili.resolveCachePolicy(listOf("search", "kotlin", "-n", "5", "--page", "2"), fullCtx)
        val b2 = bili.resolveCachePolicy(listOf("search", "kotlin", "--page=2", "--limit=5"), fullCtx)
        assertNotNull(b1)
        assertEquals(b1?.canonicalKey, b2?.canonicalKey)

        val d1 = douban.resolveCachePolicy(listOf("info", "1292052"), fullCtx)
        val d2 = douban.resolveCachePolicy(listOf("info", "movie", "1292052"), fullCtx)
        val d3 = douban.resolveCachePolicy(listOf("info", "movie:1292052"), fullCtx)
        assertNotNull(d1)
        assertEquals(d1?.canonicalKey, d2?.canonicalKey)
        assertEquals(d1?.canonicalKey, d3?.canonicalKey)

        // MCP --refresh must be forwarded untouched to the MCP connector.
        val fakeMcp = FakeConnector(
            id = ConnectorId.MCP,
            policyResolver = { _, _ -> null },
            handler = { _, _ -> CliResult.ok("tools") },
        )
        val mcpRouter = VirtualCliRouter(listOf(fakeMcp))
        mcpRouter.execute("mcp demo list --refresh", setOf(ConnectorId.MCP)) { fullCtx }
        assertEquals(listOf("demo", "list", "--refresh"), fakeMcp.lastArgs)

        // Verify 30 MB default cap and formatting helper.
        assertEquals(30L * 1024L * 1024L, DEFAULT_CONNECTOR_CACHE_MAX_BYTES)
        assertEquals("30 MB", formatCacheBytes(DEFAULT_CONNECTOR_CACHE_MAX_BYTES))
    }
}
