package app.rho.core.protocol.connectors.ths

import java.math.BigDecimal

internal object ThsCliFormatters {
    fun quote(q: ThsQuote): String = buildString {
        appendLine("${q.name} (${q.symbol}) | Tonghuashun")
        appendLine("Price (${q.priceUnit}): ${n(q.price)} | Change: ${n(q.change)} (${n(q.changePercent)}%)")
        appendLine("Open/high/low/previous close: ${n(q.open)} / ${n(q.high)} / ${n(q.low)} / ${n(q.previousClose)}")
        appendLine("Volume (${q.volumeUnit}): ${n(q.volume)} | Amount (${q.amountUnit}): ${n(q.amount)}")
        appendLine("Quote time (Asia/Shanghai): ${q.quoteTime ?: "unavailable"} | Status: ${q.marketStatus ?: "unavailable"}")
        appendLine("Fetched: ${q.fetchedAt}")
        appendLine(q.note)
        append(q.url)
    }

    fun kline(k: ThsKline): String = buildString {
        appendLine("${k.name} (${k.symbol}) | ${k.period} | adjustment=${k.adjust} | Tonghuashun")
        appendLine("Time (Asia/Shanghai) | Open | High | Low | Close | Volume (${k.volumeUnit}) | Amount (${k.amountUnit})")
        k.items.forEach { appendLine("${it.time} | ${n(it.open)} | ${n(it.high)} | ${n(it.low)} | ${n(it.close)} | ${n(it.volume)} | ${n(it.amount)}") }
        appendLine("Returned ${k.items.size}/${k.availableCount} available bars. Data as of: ${k.dataAsOf ?: "unavailable"}")
        appendLine("Fetched: ${k.fetchedAt}")
        appendLine(k.note)
        append(k.url)
    }

    fun boards(b: ThsBoards): String = buildString {
        appendLine("Tonghuashun ${b.type} directory | matches=${b.total}")
        b.items.forEach { appendLine("${it.id} | ${it.name} | ${it.url}") }
        if (b.items.isEmpty()) appendLine("No matching boards.")
        appendLine("offset=${b.offset}; nextOffset=${b.nextOffset}; hasMore=${b.hasMore}")
        append("Fetched: ${b.fetchedAt}")
    }

    fun boardInfo(b: ThsBoardInfo): String = buildString {
        appendLine("${b.name} (${b.id}) | index=${b.indexCode} | Tonghuashun")
        appendLine("Index points: ${n(b.price)} | Change: ${n(b.change)} (${n(b.changePercent)}%)")
        appendLine("Open/high/low/previous close: ${n(b.open)} / ${n(b.high)} / ${n(b.low)} / ${n(b.previousClose)}")
        appendLine("Volume (shares): ${n(b.volume)} | Amount (CNY): ${n(b.amount)} | Net inflow (CNY): ${n(b.netInflow)}")
        appendLine("Rising/falling stocks: ${b.risingCount ?: "unavailable"} / ${b.fallingCount ?: "unavailable"}")
        appendLine("Fetched: ${b.fetchedAt}")
        appendLine(b.note)
        append(b.url)
    }

    private fun n(value: Double?): String = value?.let { BigDecimal.valueOf(it).stripTrailingZeros().toPlainString() } ?: "unavailable"
}
