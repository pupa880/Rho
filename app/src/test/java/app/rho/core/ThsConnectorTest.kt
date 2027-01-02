package app.rho.core

import app.rho.core.model.ConnectorConfig
import app.rho.core.model.ConnectorId
import app.rho.core.model.CoreJson
import app.rho.core.model.formatConnectorCategorySummary
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.nio.charset.Charset
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test
import app.rho.core.protocol.cli.CliErrorCode
import app.rho.core.protocol.cli.ConnectorExecutionContext
import app.rho.core.protocol.cli.ReadApiException
import app.rho.core.protocol.cli.VirtualCliConnector
import app.rho.core.protocol.cli.VirtualCliRouter
import app.rho.core.protocol.connectors.ths.ThsApiClient
import app.rho.core.protocol.connectors.ths.ThsBoardParser
import app.rho.core.protocol.connectors.ths.ThsBoardRef
import app.rho.core.protocol.connectors.ths.ThsCliFormatters
import app.rho.core.protocol.connectors.ths.ThsConnector
import app.rho.core.protocol.connectors.ths.ThsIdParser
import app.rho.core.protocol.connectors.ths.ThsResponseParser

class ThsConnectorTest {
    private val client = OkHttpClient()
    private val fetchedAt = "2026-12-24T19:00:00+08:00"
    private fun connector(base: String = "https://unused.invalid") = ThsConnector(ThsApiClient(client, base, base) { fetchedAt })
    private fun context(c: VirtualCliConnector, permissions: Set<String> = c.permissions.map { it.id }.toSet()) =
        ConnectorExecutionContext(false, permissions, "TestFirefox/1", { error("Public market data must not read credentials") })
    private fun json(text: String) = CoreJson.Default.parseToJsonElement(text).jsonObject

    @Test fun securityAndBoardReferencesAreNormalizedWithoutConfusingShanghaiIndexAndShenzhenStock() {
        listOf("600519", "sh600519", "600519.SH", "https://stockpage.10jqka.com.cn/600519/?a=1",
            "http://basic.10jqka.com.cn/600519/company.html").forEach { assertEquals("600519", ThsIdParser.stock(it)) }
        assertEquals("000001", ThsIdParser.stock("sz000001"))
        assertEquals("000001", ThsIdParser.stock("000001"))
        assertEquals("1A0001", ThsIdParser.stock("sh000001"))
        assertEquals("1A0001", ThsIdParser.stock("000001.SH"))
        assertEquals("1A0001", ThsIdParser.stock("1a0001"))
        listOf("贵州茅台", "600519;rm", "sz600519", "sh300033", "file:///600519/", "https://evil.example/600519/",
            "https://stockpage.10jqka.com.cn.evil.example/600519/", "https://user@stockpage.10jqka.com.cn/600519/").forEach { assertNull(it, ThsIdParser.stock(it)) }
        assertEquals("industry:881121", ThsIdParser.board("https://q.10jqka.com.cn/thshy/detail/code/881121/?x=1")?.canonical)
        assertEquals("concept:301558", ThsIdParser.board("http://q.10jqka.com.cn/gn/detail/code/301558/")?.canonical)
        assertEquals("concept:301558", ThsIdParser.board("concept:301558")?.canonical)
        listOf("301558", "industry:abc", "https://evil.example/gn/detail/code/301558/", "file:///gn/detail/code/301558/").forEach {
            assertNull(it, ThsIdParser.board(it))
        }
    }

    @Test fun quotesPreservePricesSharesMissingFieldsAndActualQuoteTime() {
        val q = ThsResponseParser.quote(ThsResponseParser.json(QUOTE), "600519", fetchedAt)
        assertEquals("贵州茅台", q.name)
        assertEquals(1526.75, q.price!!, 0.0)
        assertEquals(2036232.0, q.volume!!, 0.0)
        assertEquals(-0.59, q.changePercent!!, 0.0)
        assertNull(q.low)
        assertEquals("2026-12-24 15:30", q.quoteTime)
        assertEquals("closed", q.marketStatus)
        assertEquals("CNY", q.priceUnit)
        val text = ThsCliFormatters.quote(q)
        assertTrue(text.contains("shares_or_fund_units"))
        assertTrue(text.contains("15:30"))
        assertTrue(text.contains("${q.fetchedAt}"))
        assertTrue(text.contains("https://stockpage.10jqka.com.cn/600519/"))
        val missing = ThsResponseParser.quote(json("""{"items":{"name":"Test","6":"1","10":"--"}}"""), "000001", fetchedAt)
        assertNull(missing.price)
        assertNull(missing.quoteTime)
        assertFalse(ThsCliFormatters.quote(missing).contains("0.0"))
    }

    @Test fun parserAcceptsJsonpWithoutExecutingScriptsAndRejectsHtmlAndWrongSecurities() {
        listOf("<html>private upstream error</html>", "alert(1);cb({})", "cb({bad})").forEach { body ->
            val e = assertThrows(ReadApiException::class.java) { ThsResponseParser.json(body) }
            assertFalse(e.message.orEmpty().contains("private"))
        }
        val e = assertThrows(ReadApiException::class.java) { ThsResponseParser.quote(json("""{"items":{"5":"000001"}}"""), "600519", fetchedAt) }
        assertEquals(CliErrorCode.UPSTREAM_ERROR, e.code)
    }

    @Test fun barsKeepChronologyUnitsAndDoNotReplaceOldDatesWithRetrievalTime() {
        val root = ThsResponseParser.json(KLINE)
        val k = ThsResponseParser.kline(root, "600519", "day", "none", 1, "https://stockpage.10jqka.com.cn/600519/", fetchedAt)
        assertEquals(2, k.availableCount)
        assertEquals("2026-12-23", k.dataAsOf)
        assertEquals(1, k.items.size)
        assertEquals(3046139.0, k.items.single().volume!!, 0.0)
        assertEquals(4667534800.0, k.items.single().amount!!, 0.0)
        assertEquals("贵州茅台", k.name)
        assertTrue(ThsCliFormatters.kline(k).contains("Recent upstream window"))
        val intraday = ThsResponseParser.kline(json("""{"data":"202612241500,1,2,0.9,1.5,100,150"}"""), "000001", "5min", "none", 30, "https://example.com/", fetchedAt)
        assertEquals("2026-12-24T15:00+08:00", intraday.items.single().time)
    }

    @Test fun boardDirectoryNormalizesHttpsAndDetailConvertsWanLotsAndHundredMillionYuan() {
        val boards = ThsBoardParser.boards(BOARD, "concept")
        assertEquals(1, boards.size)
        assertEquals("concept:301558", boards.single().id)
        assertEquals("https://q.10jqka.com.cn/gn/detail/code/301558/", boards.single().url)
        val info = ThsBoardParser.info(BOARD, ThsBoardRef("concept", "301558"), fetchedAt)
        assertEquals("885611", info.indexCode)
        assertEquals("阿里巴巴概念", info.name)
        assertEquals(1.07, info.changePercent!!, 0.0)
        assertEquals(12_500_000.0, info.volume!!, 0.0)
        assertEquals(150_000_000.0, info.amount!!, 0.0)
        assertEquals(-20_000_000.0, info.netInflow!!, 0.0)
        assertEquals(224, info.risingCount)
        assertEquals(115, info.fallingCount)
        assertNull(info.quoteTime)
        assertTrue(ThsCliFormatters.boardInfo(info).contains("no quote timestamp"))
        assertThrows(ReadApiException::class.java) { ThsBoardParser.boards("<html>blocked</html>", "industry") }
    }

    @Test fun permissionsHelpAndStrictFlagsAreCheckedBeforeNetwork() = runTest {
        val c = connector()
        val ctx = context(c, setOf("board.read"))
        assertFalse(c.quickPrompt(ctx).contains("ths quote"))
        assertFalse(c.quickPrompt(ctx).contains("ths board list"))
        assertTrue(c.quickPrompt(ctx).contains("Tonghuashun"))
        assertFalse(c.quickPrompt(ctx).contains("anonymous"))
        assertEquals(CliErrorCode.PERMISSION_DENIED, c.execute(listOf("quote", "600519"), ctx).errorCode)
        assertTrue(c.execute(emptyList(), ctx).output.contains("[denied]"))
        assertTrue(c.execute(emptyList(), ctx).output.contains("board list"))
        assertTrue(c.execute(listOf("board", "-h"), ctx).output.contains("board kline"))
        val help = c.execute(listOf("kline", "-h"), ctx).output
        listOf("Usage:", "Flags:", "--json", "dataAsOf", "1..140", "sh000001").forEach { assertTrue(it, help.contains(it)) }
        listOf(listOf("quote"), listOf("quote", "600519", "extra"), listOf("quote", "600519", "--unknown"),
            listOf("kline", "600519", "--period", "15min"), listOf("kline", "600519", "--limit", "141"),
            listOf("kline", "600519", "--adjust", "other"), listOf("board", "info", "301558"),
            listOf("board", "list", "--offset", "-1"), listOf("board", "list", "--limit", "0"),
            listOf("board", "list", "--type", "other")).forEach { args ->
            val result = c.execute(args, context(c))
            assertEquals(args.toString(), CliErrorCode.INVALID_ARGS, result.errorCode)
            assertTrue(result.output.contains("Usage:"))
        }
        assertEquals(CliErrorCode.UNKNOWN_COMMAND, c.execute(listOf("qutoe"), context(c)).errorCode)
    }

    @Test fun onlyDirectoryIsCachedWithCanonicalFlagsAndNoAuthScope() {
        val c = connector(); val ctx = context(c)
        val a = c.resolveCachePolicy(listOf("board", "list"), ctx)!!
        assertEquals(a, c.resolveCachePolicy(listOf("board", "list", "-t", "industry", "-k", "", "-o", "00", "-n", "20"), ctx))
        assertFalse(a.scopeByAuth)
        assertNotEquals(a, c.resolveCachePolicy(listOf("board", "list", "--type", "concept"), ctx))
        listOf(listOf("quote", "600519"), listOf("kline", "600519"), listOf("board", "info", "concept:301558"),
            listOf("board", "kline", "industry:881121"), listOf("board", "list", "-h"), listOf("board", "list", "--limit", "51")).forEach {
            assertNull(it.toString(), c.resolveCachePolicy(it, ctx))
        }
        assertNull(c.resolveCachePolicy(listOf("board", "list"), context(c, emptySet())))
        assertEquals("已启用：同花顺", formatConnectorCategorySummary(setOf(ConnectorId.TONGHUASHUN), mapOf(ConnectorId.TONGHUASHUN to ConnectorConfig(ConnectorId.TONGHUASHUN))))
    }

    @Test fun realRouterReadsAnonymousJsonpGbkDirectoryAndMapsConceptIdsToIndexEndpoints() = runTest {
        val hits = mutableListOf<String>()
        server({ ex ->
            hits += ex.requestURI.path
            assertEquals("TestFirefox/1", ex.requestHeaders.getFirst("User-Agent"))
            assertNull(ex.requestHeaders.getFirst("Cookie"))
            assertEquals("https://www.10jqka.com.cn/", ex.requestHeaders.getFirst("Referer"))
            when (ex.requestURI.path) {
                "/v6/realhead/hs_600519/last.js" -> reply(ex, QUOTE)
                "/v6/line/hs_600519/00/last.js", "/v4/line/bk_885611/01/last.js" -> reply(ex, KLINE)
                "/gn/", "/gn/detail/code/301558/" -> reply(ex, BOARD, charset = Charset.forName("GB18030"))
                else -> reply(ex, "Not found", 404)
            }
        }) { base ->
            val c = connector(base)
            val router = VirtualCliRouter(listOf(c))
            suspend fun run(command: String): JsonObject {
                val result = router.execute("$command --json", setOf(c.id)) { context(c) }
                assertFalse(result.output, result.isError)
                return json(result.output)
            }
            val quote = run("ths quote sh600519")
            assertEquals(1526.75, quote["price"]!!.jsonPrimitive.double, 0.0)
            assertEquals("Tonghuashun", quote["source"]!!.jsonPrimitive.content)
            assertEquals("shares_or_fund_units", quote["volumeUnit"]!!.jsonPrimitive.content)
            assertEquals("Asia/Shanghai", quote["timezone"]!!.jsonPrimitive.content)
            assertTrue(quote["note"]!!.jsonPrimitive.content.contains("delayed"))
            val bars = run("ths kline 600519 -n 1")
            assertEquals(1, bars["items"]!!.jsonArray.size)
            assertEquals("CNY", bars["amountUnit"]!!.jsonPrimitive.content)
            assertTrue(bars["note"]!!.jsonPrimitive.content.contains("lag"))
            val directory = run("ths board list --type concept --keyword 阿里 --limit 1")
            assertEquals("阿里巴巴概念", directory["items"]!!.jsonArray.single().jsonObject["name"]!!.jsonPrimitive.content)
            assertEquals(1, directory["nextOffset"]!!.jsonPrimitive.int)
            assertFalse(directory["hasMore"]!!.jsonPrimitive.boolean)
            val end = run("ths board list --type concept --offset 1")
            assertTrue(end["items"]!!.jsonArray.isEmpty())
            assertFalse(end["hasMore"]!!.jsonPrimitive.boolean)
            val board = run("ths board info concept:301558")
            assertEquals(JsonNull, board["quoteTime"])
            assertEquals("index_points", board["priceUnit"]!!.jsonPrimitive.content)
            run("ths board kline https://q.10jqka.com.cn/gn/detail/code/301558/ -n 1")
            assertTrue(hits.contains("/v4/line/bk_885611/01/last.js"))
            assertFalse(hits.contains("/v4/line/bk_301558/01/last.js"))
        }
    }

    @Test fun transientErrorsRetryOnceButRestrictionsAndHtmlAreSanitizedWithoutRetry() = runTest {
        val requests = AtomicInteger()
        server({ ex -> reply(ex, if (requests.incrementAndGet() == 1) "temporary" else QUOTE, if (requests.get() == 1) 502 else 200) }) { base ->
            val c = connector(base)
            assertFalse(c.execute(listOf("quote", "600519"), context(c)).isError)
            assertEquals(2, requests.get())
        }
        for (status in listOf(403, 429, 200, 302)) {
            requests.set(0)
            server({ ex -> requests.incrementAndGet(); ex.responseHeaders.add("Location", "/private"); reply(ex, "<html>private upstream token</html>", status) }) { base ->
                val c = connector(base); val result = c.execute(listOf("quote", "600519"), context(c))
                assertEquals(CliErrorCode.UPSTREAM_ERROR, result.errorCode)
                assertFalse(result.output.contains("private"))
                assertEquals(1, requests.get())
            }
        }
    }

    @Test fun cancellationClosesRequestInsteadOfReportingANetworkFailure() = runTest {
        val started = CompletableDeferred<Unit>()
        server({ ex -> started.complete(Unit); ex.close() }) { base ->
            val c = connector(base)
            val pending = async { c.execute(listOf("quote", "600519"), context(c)) }
            started.await()
            pending.cancelAndJoin()
            assertTrue(pending.isCancelled)
        }
    }

    private suspend fun server(handler: (HttpExchange) -> Unit, block: suspend (String) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex -> handler(ex) }
        server.start()
        try { block("http://127.0.0.1:${server.address.port}") } finally { server.stop(0) }
    }

    private fun reply(ex: HttpExchange, body: String, code: Int = 200, charset: Charset = Charsets.UTF_8) {
        val bytes = body.toByteArray(charset)
        ex.sendResponseHeaders(code, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    private companion object {
        const val QUOTE = """quotebridge_v6_realhead_hs_600519_last({"items":{"5":"600519","name":"贵州茅台","10":"1526.75","6":"1535.84","7":"1529.57","8":"1538.00","9":"--","13":"2036232.00","19":"3107973200.00","264648":"-9.090","199112":"-0.59","stockStatus":"闭市","time":"2026-12-24 19:33:43 北京时间","updateTime":"2026-12-24 15:30"}})"""
        const val KLINE = """cb({"name":"\\u8d35\\u5dde\\u8305\\u53f0","num":140,"data":"20261222,1500,1530,1490,1520,2000000,3000000000;20261223,1527,1539.75,1519.11,1535.84,3046139,4667534800.00"})"""
        const val BOARD = """<html><a href="http://q.10jqka.com.cn/gn/detail/code/301558/">阿里巴巴概念</a><a href="http://q.10jqka.com.cn/gn/detail/code/301558/">阿里巴巴概念</a><div class="board-hq"><h3>阿里巴巴概念<span>885611</span></h3><span class="board-xj arr-rise">1674.48</span><p class="board-zdf">17.73&nbsp;&nbsp;1.07%</p></div><div class="board-infos"><dl><dt>今开</dt><dd>1664.30</dd></dl><dl><dt>昨收</dt><dd>1656.76</dd></dl><dl><dt>最高</dt><dd>1684.79</dd></dl><dl><dt>最低</dt><dd>1660.38</dd></dl><dl><dt>成交量(万手)</dt><dd>12.50</dd></dl><dl><dt>成交额(亿)</dt><dd>1.50</dd></dl><dl><dt>资金净流入(亿)</dt><dd>-0.20</dd></dl><dl><dt>涨跌家数</dt><dd><span>224</span><span>115</span></dd></dl></div></html>"""
    }
}
