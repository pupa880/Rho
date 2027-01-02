package app.rho.core.protocol.connectors.ths

import app.rho.core.protocol.cli.CliErrorCode
import app.rho.core.protocol.cli.ReadApiException
import app.rho.core.protocol.cli.ReadContentText

/** Public board-page contracts also documented by AKShare (MIT).
 * https://github.com/akfamily/akshare/tree/main/akshare/stock/board
 * Only public HTML is read; no remote scripts are executed.
 */
internal object ThsBoardParser {
    private val links = Regex("<a\\b[^>]*href=[\"'](?:https?:)?//q\\.10jqka\\.com\\.cn/(thshy|gn)/detail/code/([0-9]{6})/?[\"'][^>]*>(.*?)</a>", OPTIONS)
    private val heading = Regex("<h3[^>]*>(.*?)<span[^>]*>([0-9]{6})</span>\\s*</h3>", OPTIONS)
    private val price = Regex("<span[^>]*class=[\"'][^\"']*board-xj[^\"']*[\"'][^>]*>(.*?)</span>", OPTIONS)
    private val change = Regex("<p[^>]*class=[\"']board-zdf[\"'][^>]*>(.*?)</p>", OPTIONS)
    private val pairs = Regex("<dt[^>]*>(.*?)</dt>\\s*<dd[^>]*>(.*?)</dd>", OPTIONS)
    private val spans = Regex("<span[^>]*>(.*?)</span>", OPTIONS)
    private val whitespace = Regex("\\s+")

    fun boards(html: String, type: String): List<ThsBoard> {
        val group = if (type == "industry") "thshy" else "gn"
        val items = links.findAll(html).filter { it.groupValues[1] == group }.mapNotNull { m ->
            val name = clean(m.groupValues[3]).takeIf(String::isNotBlank) ?: return@mapNotNull null
            val ref = ThsBoardRef(type, m.groupValues[2])
            ThsBoard(ref.canonical, type, name.take(120), ref.url)
        }.distinctBy { it.id }.toList()
        if (items.isEmpty()) throw ReadApiException(CliErrorCode.UPSTREAM_ERROR, "Tonghuashun's board directory is unavailable or its page format changed.")
        return items
    }

    fun info(html: String, ref: ThsBoardRef, fetchedAt: String): ThsBoardInfo {
        val section = html.substringAfter("board-hq", "")
        val h = heading.find(section) ?: throw ReadApiException(CliErrorCode.UPSTREAM_ERROR, "Tonghuashun's board page is unavailable or its page format changed.")
        val values = pairs.findAll(section).associate { clean(it.groupValues[1]) to it.groupValues[2] }
        fun number(key: String) = values[key]?.let(::clean)?.let(ThsResponseParser::number)
        val movement = clean(change.find(section)?.groupValues?.get(1).orEmpty()).split(whitespace)
        val counts = spans.findAll(values["涨跌家数"].orEmpty()).map { clean(it.groupValues[1]).toIntOrNull() }.toList()
        return ThsBoardInfo(ref.canonical, ref.type, clean(h.groupValues[1]).take(120), h.groupValues[2],
            ThsResponseParser.number(clean(price.find(section)?.groupValues?.get(1).orEmpty())),
            movement.getOrNull(0)?.let(ThsResponseParser::number), movement.getOrNull(1)?.let(ThsResponseParser::number),
            number("今开"), number("昨收"), number("最高"), number("最低"),
            number("成交量(万手)")?.times(1_000_000), number("成交额(亿)")?.times(100_000_000),
            number("资金净流入(亿)")?.times(100_000_000), counts.getOrNull(0), counts.getOrNull(1), ref.url, fetchedAt)
    }

    private fun clean(value: String): String = ReadContentText.clean(value).replace('\u00a0', ' ').trim()
}

private val OPTIONS = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
