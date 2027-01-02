package app.rho.core.protocol.connectors.ths

import app.rho.core.model.ConnectorId
import app.rho.core.model.ConnectorPermission
import app.rho.core.model.CoreJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToJsonElement
import app.rho.core.protocol.cli.ConnectorCachePolicy
import app.rho.core.protocol.cli.ConnectorExecutionContext
import app.rho.core.protocol.cli.ReadCall
import app.rho.core.protocol.cli.ReadCommand
import app.rho.core.protocol.cli.ReadFlag
import app.rho.core.protocol.cli.ReadOnlyConnector
import app.rho.core.protocol.cli.ReadOutput
import app.rho.core.protocol.cli.offsetFlag

internal class ThsConnector(private val api: ThsApiClient) : ReadOnlyConnector() {
    override val id = ConnectorId.TONGHUASHUN
    override val summary = "Tonghuashun stock quotes, K-lines, and industry/concept boards"
    override val showAuthStatus = false
    override fun quickPrompt(context: ConnectorExecutionContext): String = "$summary."
    override val permissions = listOf(
        ConnectorPermission("quote.read", "个股行情", "查询证券价格、涨跌幅、成交量和行情时间"),
        ConnectorPermission("kline.read", "历史 K 线", "查询近期日线、周线、月线及分钟 K 线"),
        ConnectorPermission("board.read", "行业与概念板块", "查询行业和概念板块目录、板块行情及近期指数日线"),
    )
    override val commands = listOf(
        ReadCommand("quote", "quote.read", "symbol|url", ThsIdParser::stock, schema = QUOTE, ttlMs = 0,
            description = "Stock quote snapshot", helpNote = STOCK_NOTE),
        ReadCommand("kline", "kline.read", "symbol|url", ThsIdParser::stock, flags = listOf(
            ReadFlag("period", "day", choices = setOf("day", "week", "month", "1min", "5min", "30min", "60min")),
            ReadFlag("adjust", "none", choices = setOf("none", "qfq", "hfq")), barsLimit(),
        ), schema = KLINE, ttlMs = 0, description = "Recent stock K-line bars", helpNote = "$STOCK_NOTE\n$KLINE_NOTE"),
        ReadCommand("board list", "board.read", flags = listOf(
            ReadFlag("type", "industry", "t", choices = setOf("industry", "concept")),
            ReadFlag("keyword", "", "k"), offsetFlag(), ReadFlag("limit", "20", "n", 1..50),
        ), schema = "{source,type,items:[{id,type,name,url}],total,offset,nextOffset,hasMore,fetchedAt}", ttlMs = 3_600_000,
            description = "Industry/concept board directory"),
        ReadCommand("board info", "board.read", "industry:code|concept:code|url", ::normalizeBoard,
            schema = "{source,id,type,name,indexCode,price,change,changePercent,open,previousClose,high,low,volume,amount,netInflow,risingCount,fallingCount,quoteTime,fetchedAt,priceUnit,volumeUnit,amountUnit,note,url}", ttlMs = 0,
            description = "Board quote snapshot", helpNote = BOARD_NOTE),
        ReadCommand("board kline", "board.read", "industry:code|concept:code|url", ::normalizeBoard,
            flags = listOf(barsLimit()), schema = KLINE, ttlMs = 0,
            description = "Recent board index K-lines", helpNote = "$BOARD_NOTE\n$KLINE_NOTE"),
    )

    override fun howItWorksText(): String =
        "通过统一工具 run_command 调用同花顺公开行情与板块网页，不会运行系统 shell，无需登录或保存账号凭证。\n\n" +
            "支持证券代码查询行情、近期 K 线，以及行业和概念板块目录、板块行情与指数日线。数据可能延迟，行情时间与查询时间分别返回；K 线仅查询上游近期窗口，最多返回 140 条。\n\n" +
            "接口与字段参考 AKShare One、AKShare（MIT），由 Rho 独立实现 HTTP 读取。"

    override fun resolveCachePolicy(args: List<String>, context: ConnectorExecutionContext): ConnectorCachePolicy? =
        super.resolveCachePolicy(args, context)?.copy(scopeByAuth = false)

    override suspend fun read(call: ReadCall, context: ConnectorExecutionContext): ReadOutput {
        val ua = context.defaultUserAgent
        return when (call.command.path) {
            "quote" -> api.quote(call.target, ua).let { output(it, ThsCliFormatters.quote(it)) }
            "kline" -> api.kline(call.target, call.flag("period"), call.flag("adjust"), call.int("limit"), ua)
                .let { output(it, ThsCliFormatters.kline(it)) }
            "board list" -> api.boards(call.flag("type"), call.flag("keyword"), call.int("offset"), call.int("limit"), ua)
                .let { output(it, ThsCliFormatters.boards(it)) }
            "board info" -> api.boardInfo(ThsIdParser.board(call.target)!!, ua).let { output(it, ThsCliFormatters.boardInfo(it)) }
            else -> api.boardKline(ThsIdParser.board(call.target)!!, call.int("limit"), ua).let { output(it, ThsCliFormatters.kline(it)) }
        }
    }

    // Units, provenance and freshness notes are part of the tool contract, including default values.
    private inline fun <reified T> output(value: T, text: String) = ReadOutput(outputJson.encodeToJsonElement(value), text)

    private companion object {
        val outputJson = Json(CoreJson.Default) { encodeDefaults = true }
        fun barsLimit() = ReadFlag("limit", "30", "n", 1..140)
        fun normalizeBoard(raw: String): String? = ThsIdParser.board(raw)?.canonical
        const val QUOTE = "{source,symbol,name,price,previousClose,open,high,low,change,changePercent,volume,amount,quoteTime,marketStatus,fetchedAt,timezone,priceUnit,volumeUnit,amountUnit,note,url}"
        const val KLINE = "{source,symbol,name,period,adjust,items:[{time,open,high,low,close,volume,amount}],availableCount,dataAsOf,fetchedAt,timezone,volumeUnit,amountUnit,note,url}"
        const val STOCK_NOTE = "Symbols: 600519, sh600519, 600519.SH or a stockpage URL. Bare 000001 is Ping An Bank; sh000001 (1A0001) is the SSE Composite."
        const val BOARD_NOTE = "Board references: industry:881121, concept:301558 or a board URL; use `ths board list` to find IDs."
        const val KLINE_NOTE = "K-lines read a recent upstream window, not full history. qfq=forward-adjusted, hfq=backward-adjusted, none=unadjusted."
    }
}
