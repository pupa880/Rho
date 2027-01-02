package app.rho.core.protocol.connectors.ths

import java.net.URI
import kotlinx.serialization.Serializable

@Serializable
internal data class ThsQuote(
    val symbol: String,
    val name: String,
    val price: Double?,
    val previousClose: Double?,
    val open: Double?,
    val high: Double?,
    val low: Double?,
    val change: Double?,
    val changePercent: Double?,
    val volume: Double?,
    val amount: Double?,
    val quoteTime: String?,
    val marketStatus: String?,
    val url: String,
    val fetchedAt: String,
    val source: String = "Tonghuashun",
    val timezone: String = "Asia/Shanghai",
    val volumeUnit: String = "shares_or_fund_units",
    val amountUnit: String = "CNY",
    val priceUnit: String = "CNY_or_index_points",
    val note: String = "Public quotes may be delayed. quoteTime is the upstream timestamp; fetchedAt is retrieval time.",
)

@Serializable
internal data class ThsBar(
    val time: String,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double?,
    val amount: Double?,
)

@Serializable
internal data class ThsKline(
    val symbol: String,
    val name: String,
    val period: String,
    val adjust: String,
    val items: List<ThsBar>,
    val availableCount: Int,
    val dataAsOf: String?,
    val url: String,
    val fetchedAt: String,
    val source: String = "Tonghuashun",
    val timezone: String = "Asia/Shanghai",
    val volumeUnit: String = "shares_or_fund_units",
    val amountUnit: String = "CNY",
    val note: String = "Recent upstream window only, oldest first. Bar dates may lag the latest trading session; the last bar may be incomplete.",
)

@Serializable
internal data class ThsBoard(
    val id: String,
    val type: String,
    val name: String,
    val url: String,
)

@Serializable
internal data class ThsBoards(
    val type: String,
    val items: List<ThsBoard>,
    val total: Int,
    val offset: Int,
    val nextOffset: Int,
    val hasMore: Boolean,
    val fetchedAt: String,
    val source: String = "Tonghuashun",
)

@Serializable
internal data class ThsBoardInfo(
    val id: String,
    val type: String,
    val name: String,
    val indexCode: String,
    val price: Double?,
    val change: Double?,
    val changePercent: Double?,
    val open: Double?,
    val previousClose: Double?,
    val high: Double?,
    val low: Double?,
    val volume: Double?,
    val amount: Double?,
    val netInflow: Double?,
    val risingCount: Int?,
    val fallingCount: Int?,
    val url: String,
    val fetchedAt: String,
    val source: String = "Tonghuashun",
    val quoteTime: String? = null,
    val priceUnit: String = "index_points",
    val volumeUnit: String = "shares",
    val amountUnit: String = "CNY",
    val note: String = "The board page provides no quote timestamp. fetchedAt is retrieval time, not market time; values may be delayed.",
)

internal data class ThsBoardRef(val type: String, val code: String) {
    val canonical: String get() = "$type:$code"
    val path: String get() = "/${if (type == "industry") "thshy" else "gn"}/detail/code/$code/"
    val url: String get() = "https://q.10jqka.com.cn$path"
}

internal object ThsIdParser {
    private val symbol = Regex("(?:[0-9]{6}|1A0001)")
    private val prefixed = Regex("(sh|sz|bj)([0-9]{6})", RegexOption.IGNORE_CASE)
    private val suffixed = Regex("([0-9]{6})\\.(sh|sz|bj)", RegexOption.IGNORE_CASE)
    private val stockPath = Regex("/([0-9]{6}|1A0001)(?:/.*)?", RegexOption.IGNORE_CASE)
    private val boardPath = Regex("/(thshy|gn)/detail/code/([0-9]{6})/?")
    private val board = Regex("(industry|concept):([0-9]{6})")

    fun stock(raw: String): String? {
        val value = raw.trim()
        val uri = uri(value)
        if (uri != null) {
            if (uri.host?.lowercase() !in setOf("stockpage.10jqka.com.cn", "basic.10jqka.com.cn")) return null
            return stockPath.matchEntire(uri.path.orEmpty())?.groupValues?.get(1)?.uppercase()
        }
        val normalized = value.uppercase()
        if (symbol.matches(normalized)) return normalized
        val prefix = prefixed.matchEntire(value)
        val suffix = suffixed.matchEntire(value)
        val exchange = prefix?.groupValues?.get(1) ?: suffix?.groupValues?.get(2) ?: return null
        val code = prefix?.groupValues?.get(2) ?: suffix!!.groupValues[1]
        if (exchange.equals("sh", true) && code == "000001") return "1A0001"
        val valid = when (exchange.lowercase()) {
            "sh" -> code.first() in "569"
            "sz" -> code.first() in "0123"
            else -> code.first() in "489"
        }
        return code.takeIf { valid }
    }

    fun board(raw: String): ThsBoardRef? {
        val value = raw.trim()
        val uri = uri(value)
        if (uri != null) {
            if (!uri.host.equals("q.10jqka.com.cn", true)) return null
            val match = boardPath.matchEntire(uri.path.orEmpty()) ?: return null
            return ThsBoardRef(if (match.groupValues[1] == "thshy") "industry" else "concept", match.groupValues[2])
        }
        val match = board.matchEntire(value.lowercase()) ?: return null
        return ThsBoardRef(match.groupValues[1], match.groupValues[2])
    }

    private fun uri(value: String): URI? = runCatching {
        URI(value).takeIf { it.scheme in setOf("http", "https") && it.userInfo == null && it.port in setOf(-1, 80, 443) }
    }.getOrNull()
}
