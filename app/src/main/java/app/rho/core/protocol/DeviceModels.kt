package app.rho.core.protocol

import app.rho.core.model.ConnectorPermission
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

object DevicePermissionIds {
    const val STATUS_READ = "status.read"
    const val ALARM_WRITE = "alarm.write"
    const val REMINDER_READ = "reminder.read"
    const val REMINDER_WRITE = "reminder.write"
    const val CALENDAR_READ = "calendar.read"
    const val CALENDAR_WRITE = "calendar.write"
    const val CLIPBOARD_READ = "clipboard.read"
    const val CLIPBOARD_WRITE = "clipboard.write"
    const val CONTACTS_READ = "contacts.read"
    const val LOCATION_READ = "location.read"
    const val OPEN_ACTION = "open.action"

    val ALL: List<ConnectorPermission> = listOf(
        ConnectorPermission(
            id = STATUS_READ,
            label = "时间与设备状态",
            description = "读取本地时间、时区、电量、充电状态与网络类型",
            groupId = "status",
            groupLabel = "时间与状态",
            defaultEnabled = true,
        ),
        ConnectorPermission(
            id = ALARM_WRITE,
            label = "设置闹钟与计时器",
            description = "调用系统时钟创建闹钟或倒计时（执行前会弹窗确认）",
            groupId = "alarm",
            groupLabel = "闹钟与计时器",
            defaultEnabled = true,
        ),
        ConnectorPermission(
            id = REMINDER_READ,
            label = "查看待触发提醒",
            description = "列出当前尚未触发的本地定时提醒",
            groupId = "reminder",
            groupLabel = "定时通知提醒",
            defaultEnabled = false,
        ),
        ConnectorPermission(
            id = REMINDER_WRITE,
            label = "创建与取消提醒",
            description = "安排或取消本地定时通知提醒（执行前会弹窗确认）",
            groupId = "reminder",
            groupLabel = "定时通知提醒",
            defaultEnabled = false,
        ),
        ConnectorPermission(
            id = CALENDAR_READ,
            label = "读取日历与日程",
            description = "查询日历列表、时间段内的日程与事件详情",
            groupId = "calendar",
            groupLabel = "日历",
            defaultEnabled = false,
        ),
        ConnectorPermission(
            id = CALENDAR_WRITE,
            label = "新建、修改与删除日程",
            description = "写入或修改系统日历（未授写入权限时可回退为系统编辑页；执行前会弹窗确认）",
            groupId = "calendar",
            groupLabel = "日历",
            defaultEnabled = false,
        ),
        ConnectorPermission(
            id = CLIPBOARD_READ,
            label = "读取剪贴板",
            description = "读取当前剪贴板文本（受系统限制，仅应用位于前台时可读）",
            groupId = "clipboard",
            groupLabel = "剪贴板",
            defaultEnabled = false,
        ),
        ConnectorPermission(
            id = CLIPBOARD_WRITE,
            label = "写入剪贴板",
            description = "将文本复制到系统剪贴板（执行前会弹窗确认）",
            groupId = "clipboard",
            groupLabel = "剪贴板",
            defaultEnabled = false,
        ),
        ConnectorPermission(
            id = CONTACTS_READ,
            label = "读取联系人（只读）",
            description = "按关键词搜索联系人姓名、电话与邮箱",
            groupId = "contacts",
            groupLabel = "联系人",
            defaultEnabled = false,
        ),
        ConnectorPermission(
            id = LOCATION_READ,
            label = "获取单次粗略位置",
            description = "仅在前台请求一次粗略位置，不开启后台定位",
            groupId = "location",
            groupLabel = "位置",
            defaultEnabled = false,
        ),
        ConnectorPermission(
            id = OPEN_ACTION,
            label = "跨应用动作",
            description = "打开地图导航、拨号盘、短信草稿、系统分享或系统设置（执行前会弹窗确认）",
            groupId = "open",
            groupLabel = "跨应用动作",
            defaultEnabled = false,
        ),
    )
}

enum class DeviceOsPermission(
    val displayLabel: String,
    val description: String,
    val isSpecialAccess: Boolean = false,
) {
    NOTIFICATIONS("通知权限", "用于发送本地定时提醒通知"),
    EXACT_ALARM("精确闹钟", "可选；未开启时提醒仍会触发，但可能存在数分钟延迟", isSpecialAccess = true),
    CALENDAR_READ("读取日历", "用于查询日历账号与已有日程"),
    CALENDAR_WRITE("写入日历", "用于直写新建/修改/删除日程；未开启时新建可回退为系统日历编辑页"),
    CONTACTS_READ("读取联系人", "仅用于搜索联系人姓名、电话与邮箱"),
    LOCATION_COARSE("粗略位置", "仅在前台单次获取大约位置"),
}

enum class DevicePermissionGrantState {
    GRANTED,
    DENIED,
    NOT_REQUIRED,
}

data class DevicePermissionStatus(
    val permission: DeviceOsPermission,
    val state: DevicePermissionGrantState,
) {
    val isGrantedOrNotRequired: Boolean
        get() = state != DevicePermissionGrantState.DENIED
}

@Serializable
data class DeviceTimeInfo(
    val localTime: String,
    val date: String,
    val dayOfWeek: String,
    val timezone: String,
    val utcOffset: String,
)

@Serializable
data class DeviceBatteryInfo(
    val levelPercent: Int,
    val isCharging: Boolean,
    val chargeSource: String,
)

@Serializable
data class DeviceNetworkInfo(
    val connected: Boolean,
    val transport: String,
    val metered: Boolean,
)

@Serializable
data class DeviceStatusSnapshot(
    val time: DeviceTimeInfo,
    val battery: DeviceBatteryInfo,
    val network: DeviceNetworkInfo,
)

@Serializable
data class AlarmActionResult(
    val kind: String,
    val summary: String,
    val skipUi: Boolean,
)

enum class ReminderRepeat(val cliName: String) {
    NONE("none"),
    DAILY("daily"),
    WEEKLY("weekly");

    companion object {
        fun parse(raw: String?): ReminderRepeat? = when (raw?.trim()?.lowercase()) {
            null, "", "none", "once" -> NONE
            "daily", "day" -> DAILY
            "weekly", "week" -> WEEKLY
            else -> null
        }
    }
}

@Serializable
data class ScheduledReminder(
    val id: String,
    val title: String,
    val body: String = "",
    val triggerAtEpochMs: Long,
    val repeat: String = ReminderRepeat.NONE.cliName,
    val exact: Boolean = true,
    val createdAtEpochMs: Long = 0L,
)

@Serializable
data class ScheduledReminderView(
    val id: String,
    val title: String,
    val body: String = "",
    val triggerAt: String,
    val repeat: String,
    val exact: Boolean,
    val createdAt: String,
    @Transient val triggerAtEpochMs: Long = 0L,
)

@Serializable
data class CalendarAccountInfo(
    val id: Long,
    val name: String,
    val accountName: String = "",
    val isPrimary: Boolean = false,
    val canWrite: Boolean = false,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class CalendarEventSummary(
    val id: Long,
    val calendarId: Long,
    val title: String,
    val start: String,
    val end: String,
    val allDay: Boolean = false,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val location: String = "",
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class CalendarEventDetail(
    val id: Long,
    val calendarId: Long,
    val calendarName: String = "",
    val title: String,
    val start: String,
    val end: String,
    val allDay: Boolean = false,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val location: String = "",
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val description: String = "",
    val timezone: String = "",
)

@Serializable
data class CalendarWriteResult(
    val mode: String, // "direct" or "intent_fallback"
    val eventId: Long? = null,
    val title: String,
    val start: String,
    val end: String,
    val note: String = "",
)

@Serializable
data class ClipboardReadResult(
    val hasText: Boolean,
    val text: String = "",
    val truncated: Boolean = false,
    val totalChars: Int = 0,
    val note: String = "",
)

@Serializable
data class ContactSummary(
    val id: Long,
    val displayName: String,
    val phones: List<String> = emptyList(),
    val emails: List<String> = emptyList(),
)

@Serializable
data class CoarseLocationInfo(
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float,
    val provider: String,
    val capturedAt: String,
    val ageSeconds: Long,
)

@Serializable
data class DeviceListResponse<T>(
    val items: List<T>,
    val count: Int = items.size,
)

@Serializable
data class DeviceOkResponse(
    val ok: Boolean,
    val message: String,
    val id: String = "",
)

/**
 * Parses human/ISO date-time arguments and relative offsets into epoch milliseconds.
 */
object DeviceTimeParser {
    private val DATE_TIME_MIN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    private val DATE_TIME_SEC = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    private val ISO_LOCAL_MIN = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm")
    private val ISO_LOCAL_SEC = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")
    private val DATE_ONLY = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    private val TIME_ONLY = DateTimeFormatter.ofPattern("HH:mm")
    private val RELATIVE_RE = Regex("""^\+(\d+)\s*([smhdw])$""", RegexOption.IGNORE_CASE)
    private val DAY_NAME_MAP = mapOf(
        "mon" to 2, "monday" to 2, "1" to 2,
        "tue" to 3, "tuesday" to 3, "2" to 3,
        "wed" to 4, "wednesday" to 4, "3" to 4,
        "thu" to 5, "thursday" to 5, "4" to 5,
        "fri" to 6, "friday" to 6, "5" to 6,
        "sat" to 7, "saturday" to 7, "6" to 7,
        "sun" to 1, "sunday" to 1, "7" to 1,
    )

    fun formatEpochMs(epochMs: Long, zoneId: ZoneId = ZoneId.systemDefault()): String {
        if (epochMs <= 0L) return ""
        return Instant.ofEpochMilli(epochMs).atZone(zoneId).format(DATE_TIME_MIN)
    }

    fun parseEpochMs(
        raw: String,
        zoneId: ZoneId = ZoneId.systemDefault(),
        nowEpochMs: Long = System.currentTimeMillis(),
        allowPast: Boolean = true,
    ): Result<Long> = runCatching {
        val trimmed = raw.trim()
        require(trimmed.isNotEmpty()) { "Time value cannot be empty." }

        RELATIVE_RE.matchEntire(trimmed)?.let { m ->
            val amount = m.groupValues[1].toLong()
            val unit = m.groupValues[2].lowercase()
            val millis = when (unit) {
                "s" -> amount * 1_000L
                "m" -> amount * 60_000L
                "h" -> amount * 3_600_000L
                "d" -> amount * 86_400_000L
                "w" -> amount * 7 * 86_400_000L
                else -> error("Unsupported relative unit: $unit")
            }
            return@runCatching nowEpochMs + millis
        }

        // ISO-8601 instant with explicit offset or Z
        if (trimmed.endsWith("Z", ignoreCase = true) ||
            (trimmed.contains('T') && Regex("""[+-]\d{2}:?\d{2}$""").containsMatchIn(trimmed))
        ) {
            return@runCatching Instant.parse(trimmed).toEpochMilli()
        }

        val normalized = trimmed.replace('/', '-')
        val dateTimeFormatters = listOf(DATE_TIME_SEC, DATE_TIME_MIN, ISO_LOCAL_SEC, ISO_LOCAL_MIN)
        for (fmt in dateTimeFormatters) {
            val parsed = try {
                LocalDateTime.parse(normalized, fmt)
            } catch (_: DateTimeParseException) {
                null
            }
            if (parsed != null) {
                return@runCatching parsed.atZone(zoneId).toInstant().toEpochMilli()
            }
        }

        try {
            val date = LocalDate.parse(normalized, DATE_ONLY)
            return@runCatching date.atStartOfDay(zoneId).toInstant().toEpochMilli()
        } catch (_: DateTimeParseException) {
            // continue
        }

        try {
            val time = LocalTime.parse(normalized, TIME_ONLY)
            val nowZoned = Instant.ofEpochMilli(nowEpochMs).atZone(zoneId)
            var candidate = nowZoned.toLocalDate().atTime(time).atZone(zoneId)
            if (!allowPast && candidate.toInstant().toEpochMilli() <= nowEpochMs) {
                candidate = candidate.plusDays(1)
            }
            return@runCatching candidate.toInstant().toEpochMilli()
        } catch (_: DateTimeParseException) {
            // fall through
        }

        throw IllegalArgumentException(
            "Invalid time \"$raw\". Use yyyy-MM-dd HH:mm, yyyy-MM-dd, HH:mm, or relative +15m/+2h/+1d."
        )
    }

    /** Parses comma-separated weekdays into java.util.Calendar day constants (Sun=1..Sat=7). */
    fun parseAlarmDays(raw: String?): Result<List<Int>> = runCatching {
        if (raw.isNullOrBlank()) return@runCatching emptyList()
        val result = LinkedHashSet<Int>()
        for (token in raw.split(',', ' ', ';')) {
            val clean = token.trim().lowercase()
            if (clean.isEmpty()) continue
            val day = DAY_NAME_MAP[clean]
                ?: throw IllegalArgumentException("Invalid weekday \"$token\". Use mon,tue,wed,thu,fri,sat,sun (or 1-7).")
            result.add(day)
        }
        result.toList()
    }
}
