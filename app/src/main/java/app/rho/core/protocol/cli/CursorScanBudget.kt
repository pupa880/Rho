package app.rho.core.protocol.cli

import kotlinx.coroutines.delay
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

private val ISO_DATE_RE = Regex("""^(\d{4})-(\d{2})-(\d{2})$""")
private val ISO_DATE_TIME_RE = Regex("""^(\d{4})-(\d{2})-(\d{2})[ T](\d{2}):(\d{2})(?::(\d{2}))?$""")
private val SHORT_MONTH_DAY_RE = Regex("""^(\d{2})-(\d{2})$""")
private val WEIBO_RFC_FORMATTER = DateTimeFormatter.ofPattern("EEE MMM dd HH:mm:ss Z yyyy", Locale.ENGLISH)

/**
 * Shared client-side filter + scan budget parameters for cursor-paginated time-ordered streams
 * (e.g. `bili user dynamics`, `weibo user posts`).
 */
data class CursorScanParams(
    val sinceSec: Long? = null,
    val untilSec: Long? = null,
    val keyword: String = "",
    val typeFilter: String = "",
    val maxPages: Int = 1,
) {
    val hasFilter: Boolean
        get() = sinceSec != null || untilSec != null || keyword.isNotEmpty() || typeFilter.isNotEmpty()
}

data class CursorScanBatch<T, C>(
    val items: List<T>,
    val nextCursor: C?,
    val hasMore: Boolean,
)

data class CursorScanOutcome<T, C>(
    val items: List<T>,
    val nextCursor: C?,
    val hasMore: Boolean,
    val pagesScanned: Int,
    val scannedCount: Int,
    val hitScanLimit: Boolean,
)

/**
 * Parses `YYYY-MM-DD` (or ISO datetime) into Unix epoch seconds using the given [zone].
 * For date-only inputs, [endOfDay] returns `23:59:59` when true or `00:00:00` when false.
 */
internal fun parseScanDateBound(
    raw: String?,
    endOfDay: Boolean,
    zone: ZoneId = ZoneId.systemDefault(),
): Result<Long?> {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return Result.success(null)

    ISO_DATE_RE.matchEntire(trimmed)?.let {
        return runCatching {
            val date = LocalDate.parse(trimmed)
            val zdt = if (endOfDay) date.atTime(23, 59, 59).atZone(zone) else date.atStartOfDay(zone)
            zdt.toEpochSecond()
        }
    }
    ISO_DATE_TIME_RE.matchEntire(trimmed)?.let { m ->
        return runCatching {
            val sec = m.groupValues[6].takeIf { it.isNotEmpty() }?.toInt() ?: 0
            val ldt = LocalDateTime.of(
                m.groupValues[1].toInt(),
                m.groupValues[2].toInt(),
                m.groupValues[3].toInt(),
                m.groupValues[4].toInt(),
                m.groupValues[5].toInt(),
                sec,
            )
            ldt.atZone(zone).toEpochSecond()
        }
    }
    return Result.failure(IllegalArgumentException("Invalid date \"$trimmed\". Expected YYYY-MM-DD or YYYY-MM-DD HH:MM."))
}

/**
 * Best-effort timestamp parser for upstream `createdAt` strings (RFC-822, ISO, `MM-DD`).
 * Returns `null` for relative labels such as `"刚刚"` or `"3分钟前"` so they never trigger early stop.
 */
internal fun parseLooseTimestampSec(
    raw: String?,
    zone: ZoneId = ZoneId.systemDefault(),
): Long? {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    try {
        return ZonedDateTime.parse(trimmed, WEIBO_RFC_FORMATTER).toEpochSecond()
    } catch (_: Exception) {
    }
    ISO_DATE_TIME_RE.matchEntire(trimmed)?.let { m ->
        return runCatching {
            val sec = m.groupValues[6].takeIf { it.isNotEmpty() }?.toInt() ?: 0
            LocalDateTime.of(
                m.groupValues[1].toInt(),
                m.groupValues[2].toInt(),
                m.groupValues[3].toInt(),
                m.groupValues[4].toInt(),
                m.groupValues[5].toInt(),
                sec,
            ).atZone(zone).toEpochSecond()
        }.getOrNull()
    }
    ISO_DATE_RE.matchEntire(trimmed)?.let {
        return runCatching { LocalDate.parse(trimmed).atStartOfDay(zone).toEpochSecond() }.getOrNull()
    }
    SHORT_MONTH_DAY_RE.matchEntire(trimmed)?.let { m ->
        return runCatching {
            val year = LocalDate.now(zone).year
            LocalDate.of(year, m.groupValues[1].toInt(), m.groupValues[2].toInt())
                .atStartOfDay(zone)
                .toEpochSecond()
        }.getOrNull()
    }
    return null
}

/**
 * Pulls pages from a reverse-chronological cursor stream under an explicit [CursorScanParams.maxPages]
 * scan budget, applying time bounds, keyword/type filters, and early stop once non-pinned items
 * pass older than [CursorScanParams.sinceSec].
 */
internal suspend fun <T, C> scanCursorStream(
    initialCursor: C,
    limit: Int,
    params: CursorScanParams,
    interPageDelayMs: Long = 120L,
    timestampSecOf: (T) -> Long?,
    isPinnedOf: (T) -> Boolean = { false },
    matchesExtra: (T) -> Boolean = { true },
    fetchPage: suspend (cursor: C) -> Result<CursorScanBatch<T, C>>,
): Result<CursorScanOutcome<T, C>> {
    val safeLimit = limit.coerceAtLeast(1)
    val safeMaxPages = params.maxPages.coerceIn(1, MAX_SCAN_PAGES)
    val matched = ArrayList<T>(safeLimit)
    var cursor = initialCursor
    var pagesScanned = 0
    var scannedCount = 0
    var lastHasMore = false
    var reachedBeforeSince = false
    var lastNextCursor: C? = null

    while (pagesScanned < safeMaxPages && matched.size < safeLimit) {
        if (pagesScanned > 0 && interPageDelayMs > 0L) delay(interPageDelayMs)
        val batch = fetchPage(cursor).getOrElse { err ->
            // If later pages fail after already scanning page 1 successfully, return partial results cleanly.
            if (pagesScanned == 0) return Result.failure(err)
            return Result.success(
                CursorScanOutcome(
                    items = matched,
                    nextCursor = lastNextCursor,
                    hasMore = true,
                    pagesScanned = pagesScanned,
                    scannedCount = scannedCount,
                    hitScanLimit = true,
                )
            )
        }
        pagesScanned++
        scannedCount += batch.items.size
        lastHasMore = batch.hasMore
        lastNextCursor = batch.nextCursor

        var sawNonPinnedOlderThanSince = false
        for (item in batch.items) {
            val ts = timestampSecOf(item)
            val pinned = isPinnedOf(item)
            if (params.sinceSec != null && ts != null && ts < params.sinceSec) {
                if (!pinned) sawNonPinnedOlderThanSince = true
                continue
            }
            if (params.untilSec != null && ts != null && ts > params.untilSec) {
                continue
            }
            if (matchesExtra(item)) {
                matched.add(item)
                if (matched.size >= safeLimit) break
            }
        }

        if (sawNonPinnedOlderThanSince) {
            reachedBeforeSince = true
            break
        }
        if (!batch.hasMore || batch.nextCursor == null || batch.items.isEmpty()) break
        if (batch.nextCursor is String && batch.nextCursor.isBlank()) break
        cursor = batch.nextCursor
    }

    val hasMoreEffective = lastHasMore && !reachedBeforeSince
    val hitLimit = hasMoreEffective && matched.size < safeLimit && pagesScanned >= safeMaxPages
    return Result.success(
        CursorScanOutcome(
            items = matched,
            nextCursor = if (hasMoreEffective) lastNextCursor else null,
            hasMore = hasMoreEffective,
            pagesScanned = pagesScanned,
            scannedCount = scannedCount,
            hitScanLimit = hitLimit,
        )
    )
}

internal fun parseCursorScanParams(
    parsed: ParsedCliArgs,
    supportsType: Boolean = false,
): Result<CursorScanParams> {
    val sinceSec = parseScanDateBound(parsed.stringFlag("since"), endOfDay = false)
        .getOrElse { return Result.failure(it) }
    val untilSec = parseScanDateBound(parsed.stringFlag("until"), endOfDay = true)
        .getOrElse { return Result.failure(it) }
    if (sinceSec != null && untilSec != null && sinceSec > untilSec) {
        return Result.failure(IllegalArgumentException("--since must be earlier than or equal to --until."))
    }
    val keyword = parsed.stringFlag("keyword")?.trim().orEmpty()
    val typeFilter = if (supportsType) parsed.stringFlag("type")?.trim()?.lowercase().orEmpty() else ""
    val hasFilter = sinceSec != null || untilSec != null || keyword.isNotEmpty() || typeFilter.isNotEmpty()
    val defaultMaxPages = if (hasFilter) DEFAULT_FILTERED_SCAN_PAGES else 1
    val maxPages = parsed.intFlag("max-pages", default = defaultMaxPages, min = 1, max = MAX_SCAN_PAGES)
        .getOrElse { return Result.failure(it) }
    return Result.success(
        CursorScanParams(
            sinceSec = sinceSec,
            untilSec = untilSec,
            keyword = keyword,
            typeFilter = typeFilter,
            maxPages = maxPages,
        )
    )
}

internal fun formatScanSummaryLine(pagesScanned: Int, scannedCount: Int, matchedCount: Int, hitScanLimit: Boolean): String? {
    if (pagesScanned <= 1 && !hitScanLimit) return null
    val limitNote = if (hitScanLimit) "（已达扫描页数上限，可用游标续扫或加大 --max-pages）" else ""
    return "扫描：$pagesScanned 页 / $scannedCount 条，命中 $matchedCount 条$limitNote"
}

internal const val MAX_SCAN_PAGES = 10
internal const val DEFAULT_FILTERED_SCAN_PAGES = 5

@Suppress("unused")
private fun nowEpochSec(): Long = Instant.now().epochSecond
