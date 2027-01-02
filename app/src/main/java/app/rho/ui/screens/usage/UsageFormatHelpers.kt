package app.rho.ui.screens.usage

import app.rho.core.model.CurrencyTotals
import app.rho.core.model.UsageCurrency
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val USAGE_DATE_TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("MM/dd HH:mm")

internal object UsageCostFormatter {

    fun formatMoney(amount: Double, currency: UsageCurrency): String {
        val safe = amount.coerceAtLeast(0.0)
        return when {
            safe == 0.0 -> "${currency.symbol}0.00"
            safe < 0.0001 -> "<${currency.symbol}0.0001"
            safe < 0.01 -> "${currency.symbol}${String.format(Locale.US, "%.4f", safe)}"
            safe < 1.0 -> "${currency.symbol}${String.format(Locale.US, "%.3f", safe)}"
            else -> "${currency.symbol}${String.format(Locale.US, "%.2f", safe)}"
        }
    }

    fun formatCurrencyTotals(
        totals: CurrencyTotals,
        convertToCny: Boolean,
        usdToCnyRate: Double,
        unpricedCount: Int = 0,
    ): String {
        if (convertToCny && totals.hasAny) {
            val cny = totals.toConvertedCny(usdToCnyRate)
            val base = "≈ ${formatMoney(cny, UsageCurrency.CNY)}"
            return if (unpricedCount > 0) "$base*" else base
        }
        val parts = ArrayList<String>(2)
        if (totals.cny > 0.0) parts.add(formatMoney(totals.cny, UsageCurrency.CNY))
        if (totals.usd > 0.0) parts.add(formatMoney(totals.usd, UsageCurrency.USD))
        return when {
            parts.isNotEmpty() -> {
                val joined = parts.joinToString(" + ")
                if (unpricedCount > 0) "$joined*" else joined
            }
            unpricedCount > 0 -> "未定价"
            else -> "¥0.00"
        }
    }

    fun formatRateNumber(value: Double?): String {
        if (value == null) return ""
        return if (value == value.toLong().toDouble()) {
            value.toLong().toString()
        } else {
            value.toBigDecimal().stripTrailingZeros().toPlainString()
        }
    }

    fun formatDateTime(timestampMs: Long): String {
        if (timestampMs <= 0L) return ""
        return USAGE_DATE_TIME_FMT.format(Instant.ofEpochMilli(timestampMs).atZone(ZoneId.systemDefault()))
    }

    fun formatCompactLong(value: Long): String {
        if (value < 1_000L) return value.toString()
        if (value < 1_000_000L) {
            val k = value / 1_000.0
            val rounded = Math.round(k * 10.0) / 10.0
            if (rounded >= 1_000.0) return "1m"
            val str = if (rounded == rounded.toLong().toDouble()) {
                rounded.toLong().toString()
            } else {
                String.format(Locale.US, "%.1f", rounded)
            }
            return "${str}k"
        }
        val m = value / 1_000_000.0
        val rounded = Math.round(m * 10.0) / 10.0
        val str = if (rounded == rounded.toLong().toDouble()) {
            rounded.toLong().toString()
        } else {
            String.format(Locale.US, "%.1f", rounded)
        }
        return "${str}m"
    }
}
