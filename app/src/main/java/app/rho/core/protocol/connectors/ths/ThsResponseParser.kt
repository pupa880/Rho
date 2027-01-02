package app.rho.core.protocol.connectors.ths

import app.rho.core.model.CoreJson
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlinx.serialization.json.JsonObject
import app.rho.core.protocol.cli.CliErrorCode
import app.rho.core.protocol.cli.ReadApiException
import app.rho.core.protocol.cli.ReadContentText
import app.rho.core.protocol.cli.rObject
import app.rho.core.protocol.cli.rString

/** Field contracts independently implemented from akshare-one's MIT-licensed ths/{constants,utils}.py.
 * https://github.com/zwldarren/akshare-one/tree/main/src/akshare_one/ths
 */
internal object ThsResponseParser {
    private val jsonp = Regex("^[A-Za-z_$][A-Za-z0-9_$]*\\s*\\((.*)\\)\\s*;?$", RegexOption.DOT_MATCHES_ALL)
    private val dated = DateTimeFormatter.BASIC_ISO_DATE
    private val timed = DateTimeFormatter.ofPattern("uuuuMMddHHmm")

    fun json(text: String): JsonObject {
        val raw = text.trim().removePrefix("\uFEFF")
        val body = if (raw.startsWith('{')) raw else jsonp.matchEntire(raw)?.groupValues?.get(1)
            ?: throw ReadApiException(CliErrorCode.UPSTREAM_ERROR, "Tonghuashun returned an unexpected response format.")
        return runCatching { CoreJson.Default.parseToJsonElement(body) as? JsonObject }.getOrNull()
            ?: throw ReadApiException(CliErrorCode.UPSTREAM_ERROR, "Tonghuashun returned invalid JSON.")
    }

    fun quote(root: JsonObject, symbol: String, fetchedAt: String): ThsQuote {
        val fields = root + root.rObject("items")
        fun value(key: String) = (fields[key] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
        val code = value("5")
        if (code.isNotBlank() && code != symbol) throw ReadApiException(CliErrorCode.UPSTREAM_ERROR, "Tonghuashun returned a different security.")
        val name = ReadContentText.unescape(value("name")).take(120)
        if (name.isBlank() && fields.keys.none { it in setOf("10", "6", "7") }) {
            throw ReadApiException(CliErrorCode.NOT_FOUND, "No quote is available for this security.")
        }
        return ThsQuote(symbol, name, number(value("10")), number(value("6")), number(value("7")), number(value("8")), number(value("9")),
            number(value("264648")), number(value("199112")), number(value("13")), number(value("19")),
            value("updateTime").takeIf { it.isNotBlank() }?.take(40), marketStatus(value("stockStatus")),
            "https://stockpage.10jqka.com.cn/$symbol/", fetchedAt,
            priceUnit = if (symbol == "1A0001" || symbol.startsWith("399")) "index_points" else "CNY")
    }

    fun kline(root: JsonObject, symbol: String, period: String, adjust: String, limit: Int, url: String, fetchedAt: String): ThsKline {
        if (!root.containsKey("data")) throw ReadApiException(CliErrorCode.UPSTREAM_ERROR, "Tonghuashun returned no K-line series.")
        val rows = root.rString("data").split(';').filter(String::isNotBlank)
        val bars = rows.mapNotNull(::bar).distinctBy { it.time }.sortedBy { it.time }
        if (rows.isNotEmpty() && bars.isEmpty()) throw ReadApiException(CliErrorCode.UPSTREAM_ERROR, "Tonghuashun returned unreadable K-line rows.")
        if (bars.isEmpty()) throw ReadApiException(CliErrorCode.NOT_FOUND, "No bars are available for this period. Try another period or security.")
        return ThsKline(symbol, ReadContentText.unescape(root.rString("name")).take(120), period, adjust, bars.takeLast(limit),
            bars.size, bars.lastOrNull()?.time, url, fetchedAt)
    }

    private fun bar(raw: String): ThsBar? {
        val p = raw.split(',')
        if (p.size < 7) return null
        val time = runCatching {
            when (p[0].length) {
                8 -> LocalDate.parse(p[0], dated).toString()
                12 -> LocalDateTime.parse(p[0], timed).atOffset(java.time.ZoneOffset.ofHours(8)).toString()
                else -> null
            }
        }.getOrNull() ?: return null
        return ThsBar(time, number(p[1]) ?: return null, number(p[2]) ?: return null, number(p[3]) ?: return null,
            number(p[4]) ?: return null, number(p[5]), number(p[6]))
    }

    internal fun number(raw: String): Double? = raw.trim().removeSuffix("%").toDoubleOrNull()?.takeIf(Double::isFinite)

    private fun marketStatus(raw: String): String? = when (raw) {
        "闭市", "休市" -> "closed"
        "交易中", "交易" -> "trading"
        "停牌" -> "suspended"
        "未开盘" -> "pre_open"
        else -> null
    }
}
