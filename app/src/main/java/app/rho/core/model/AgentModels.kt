package app.rho.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID

@Serializable
enum class AgentTaskKind(val cliName: String, val label: String) {
    WATCHER("watcher", "条件监控"),
    SCHEDULED_PROMPT("scheduled", "定时任务"),
    ONE_SHOT("once", "一次性提醒"),
    ;

    companion object {
        fun fromCliName(raw: String?): AgentTaskKind? = when (raw?.trim()?.lowercase()) {
            "watcher", "watch", "monitor" -> WATCHER
            "scheduled", "schedule", "recurring", "prompt" -> SCHEDULED_PROMPT
            "once", "one_shot", "oneshot", "followup", "follow_up" -> ONE_SHOT
            else -> null
        }
    }
}

@Serializable
sealed interface AgentTaskSchedule {
    @Serializable
    @SerialName("once")
    data class Once(val triggerAtEpochMs: Long) : AgentTaskSchedule

    @Serializable
    @SerialName("interval")
    data class Interval(val intervalMinutes: Int = DEFAULT_INTERVAL_MINUTES) : AgentTaskSchedule {
        val effectiveMinutes: Int
            get() = intervalMinutes.coerceIn(MIN_INTERVAL_MINUTES, MAX_INTERVAL_MINUTES)
    }

    @Serializable
    @SerialName("daily")
    data class Daily(val hour: Int, val minute: Int) : AgentTaskSchedule {
        val effectiveHour: Int get() = hour.coerceIn(0, 23)
        val effectiveMinute: Int get() = minute.coerceIn(0, 59)
    }

    @Serializable
    @SerialName("weekly")
    data class Weekly(
        /** ISO day-of-week numbers: 1 = Monday .. 7 = Sunday. */
        val daysOfWeek: List<Int>,
        val hour: Int,
        val minute: Int,
    ) : AgentTaskSchedule {
        val effectiveDays: List<Int>
            get() = daysOfWeek.filter { it in 1..7 }.distinct().sorted().ifEmpty { listOf(1) }
        val effectiveHour: Int get() = hour.coerceIn(0, 23)
        val effectiveMinute: Int get() = minute.coerceIn(0, 59)
    }

    companion object {
        const val MIN_INTERVAL_MINUTES: Int = 15
        const val DEFAULT_INTERVAL_MINUTES: Int = 30
        const val MAX_INTERVAL_MINUTES: Int = 7 * 24 * 60
    }
}

@Serializable
enum class AgentBackgroundScope(
    val cliName: String,
    val label: String,
    val maxPerRun: Int,
) {
    CALENDAR_CREATE("calendar.create", "自动新增日历日程", maxPerRun = 5),
    REMINDER_CREATE("reminder.create", "自动新增本地提醒", maxPerRun = 5),
    ;

    companion object {
        fun fromCliName(raw: String?): AgentBackgroundScope? =
            entries.firstOrNull { it.cliName.equals(raw?.trim(), ignoreCase = true) }
    }
}

@Serializable
data class AgentSecretMeta(
    val name: String,
    /** Permitted destination hostnames (exact `api.example.com` or suffix `.example.com` / `*.example.com`). */
    val allowedHosts: List<String> = emptyList(),
    val updatedAt: Long = System.currentTimeMillis(),
) {
    fun matchesHost(rawHost: String): Boolean {
        val host = rawHost.trim().lowercase().trimEnd('.')
        if (host.isEmpty() || allowedHosts.isEmpty()) return false
        return allowedHosts.any { pattern ->
            val clean = pattern.trim().lowercase().trimEnd('.')
            when {
                clean.isEmpty() -> false
                clean.startsWith("*.") -> {
                    val suffix = clean.removePrefix("*.")
                    host == suffix || host.endsWith(".$suffix")
                }
                clean.startsWith(".") -> {
                    val suffix = clean.removePrefix(".")
                    host == suffix || host.endsWith(".$suffix")
                }
                else -> host == clean
            }
        }
    }

    companion object {
        val VALID_NAME_RE = Regex("""^[A-Z][A-Z0-9_]{0,47}$""")

        fun normalizeName(raw: String): String =
            raw.trim().uppercase().replace(Regex("""[^A-Z0-9_]"""), "_").take(48)
    }
}

@Serializable
enum class AgentTaskRunStatus(val label: String) {
    OK_NO_CHANGE("无更新"),
    TRIGGERED("已触发"),
    NO_ACTION("静默跳过"),
    ERROR("执行失败"),
    SKIPPED_QUIET_HOURS("免打扰顺延"),
    SKIPPED_OFFLINE_EXPIRED("离线过期跳过"),
}

@Serializable
data class AgentTask(
    val id: String = UUID.randomUUID().toString().take(8),
    val name: String,
    val kind: AgentTaskKind,
    val enabled: Boolean = true,
    val pausedReason: String? = null,
    val schedule: AgentTaskSchedule,
    /**
     * QuickJS probe script for [AgentTaskKind.WATCHER]. Executed with zero LLM tokens.
     * Receives `STATE` (parsed JSON or null) and `NOW_MS`, plus async `cli(cmd)` and `fs_*`.
     * Must return `{ triggered: boolean, payload?: string|object, state?: object }`.
     */
    val probeScript: String? = null,
    /** Persisted JSON state watermark passed into [probeScript] as `STATE`. */
    val stateJson: String? = null,
    /** Instruction sent to the LLM when the task triggers (or on schedule). */
    val prompt: String,
    val respectQuietHours: Boolean = true,
    /** Narrow low-risk device write scopes explicitly pre-authorized by the user for unattended runs. */
    val allowedBackgroundScopes: Set<AgentBackgroundScope> = emptySet(),
    val consecutiveFailures: Int = 0,
    val maxFailuresBeforePause: Int = DEFAULT_MAX_FAILURES,
    val lastCheckedAtMs: Long? = null,
    val lastTriggeredAtMs: Long? = null,
    val nextRunAtMs: Long? = null,
    val lastStatus: AgentTaskRunStatus? = null,
    val lastSummary: String? = null,
    val lastError: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
) {
    val isExactAlarmCandidate: Boolean
        get() = schedule is AgentTaskSchedule.Once ||
            schedule is AgentTaskSchedule.Daily ||
            schedule is AgentTaskSchedule.Weekly

    companion object {
        const val DEFAULT_MAX_FAILURES: Int = 5
    }
}

@Serializable
data class AgentTaskRunLog(
    val id: String = UUID.randomUUID().toString(),
    val taskId: String,
    val taskName: String,
    val startedAtMs: Long = System.currentTimeMillis(),
    val durationMs: Long = 0L,
    val status: AgentTaskRunStatus,
    val summary: String? = null,
    val error: String? = null,
)

@Serializable
data class AgentSettings(
    /** Optional dedicated provider/model for background tasks & check-ins; null reuses rho agent's current model. */
    val backgroundProviderId: String? = null,
    val backgroundModelId: String? = null,
    /** Periodic proactive check-in (Heartbeat): agent checks memory/context and only messages if worthwhile. */
    val checkInEnabled: Boolean = true,
    /** Minutes since midnight in local timezone (e.g. 540 = 09:00, 1200 = 20:00). */
    val checkInTimesMinutes: List<Int> = DEFAULT_CHECK_IN_TIMES,
    val lastCheckInAtMs: Long? = null,
    /** Quiet hours during which non-urgent background tasks defer until quiet hours end. */
    val quietHoursEnabled: Boolean = true,
    val quietStartMinutes: Int = DEFAULT_QUIET_START_MINUTES,
    val quietEndMinutes: Int = DEFAULT_QUIET_END_MINUTES,
    /** Unread proactive message count shown on the pinned rho agent entry in the drawer. */
    val unreadProactiveCount: Int = 0,
    /** Metadata for Keystore-encrypted API secrets exposed to rho agent as host-restricted placeholders. */
    val secrets: List<AgentSecretMeta> = emptyList(),
    /** Whether the user has completed the initial rho agent setup wizard. */
    val setupCompleted: Boolean = false,
    /** Max tool-call rounds allowed during a single background agent task or check-in. */
    val maxTaskToolRounds: Int = DEFAULT_MAX_TASK_TOOL_ROUNDS,
    /** Overall timeout (seconds) for a single background LLM loop. */
    val taskTimeoutSeconds: Int = DEFAULT_TASK_TIMEOUT_SECONDS,
    /** Timeout (seconds) for Stage-1 QuickJS watcher probe scripts. */
    val probeTimeoutSeconds: Int = DEFAULT_PROBE_TIMEOUT_SECONDS,
    /** Default consecutive non-network failures before a task auto-pauses. */
    val maxFailuresBeforePause: Int = AgentTask.DEFAULT_MAX_FAILURES,
) {
    fun normalized(): AgentSettings {
        val cleanCheckIns = checkInTimesMinutes
            .map { it.coerceIn(0, MINUTES_PER_DAY - 1) }
            .distinct()
            .sorted()
            .take(MAX_CHECK_IN_SLOTS)
            .ifEmpty { DEFAULT_CHECK_IN_TIMES }
        return copy(
            checkInTimesMinutes = cleanCheckIns,
            quietStartMinutes = quietStartMinutes.coerceIn(0, MINUTES_PER_DAY - 1),
            quietEndMinutes = quietEndMinutes.coerceIn(0, MINUTES_PER_DAY - 1),
            unreadProactiveCount = unreadProactiveCount.coerceAtLeast(0),
            maxTaskToolRounds = maxTaskToolRounds.coerceIn(4, 60),
            taskTimeoutSeconds = taskTimeoutSeconds.coerceIn(30, 1_200),
            probeTimeoutSeconds = probeTimeoutSeconds.coerceIn(10, 300),
            maxFailuresBeforePause = maxFailuresBeforePause.coerceIn(1, 20),
        )
    }

    /** Returns a human-readable quiet-hours window string if [schedule] fires inside quiet hours. */
    fun quietHoursConflictWindow(
        schedule: AgentTaskSchedule,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String? {
        if (!quietHoursEnabled || quietStartMinutes == quietEndMinutes) return null
        val firesInQuiet = when (schedule) {
            is AgentTaskSchedule.Once -> isInQuietHours(schedule.triggerAtEpochMs, zoneId)
            is AgentTaskSchedule.Daily -> isMinuteInQuietHours(schedule.effectiveHour * 60 + schedule.effectiveMinute)
            is AgentTaskSchedule.Weekly -> isMinuteInQuietHours(schedule.effectiveHour * 60 + schedule.effectiveMinute)
            is AgentTaskSchedule.Interval -> false
        }
        if (!firesInQuiet) return null
        return "${formatMinutesOfDay(quietStartMinutes)}-${formatMinutesOfDay(quietEndMinutes)}"
    }

    private fun isMinuteInQuietHours(minuteOfDay: Int): Boolean =
        if (quietStartMinutes < quietEndMinutes) {
            minuteOfDay in quietStartMinutes until quietEndMinutes
        } else {
            minuteOfDay >= quietStartMinutes || minuteOfDay < quietEndMinutes
        }

    fun isInQuietHours(nowMs: Long, zoneId: ZoneId = ZoneId.systemDefault()): Boolean {
        if (!quietHoursEnabled) return false
        if (quietStartMinutes == quietEndMinutes) return false
        val local = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalTime()
        val nowMin = local.hour * 60 + local.minute
        return if (quietStartMinutes < quietEndMinutes) {
            nowMin in quietStartMinutes until quietEndMinutes
        } else {
            // Spans midnight (e.g. 23:00 .. 08:00)
            nowMin >= quietStartMinutes || nowMin < quietEndMinutes
        }
    }

    fun nextQuietHoursEndEpochMs(nowMs: Long, zoneId: ZoneId = ZoneId.systemDefault()): Long {
        if (!isInQuietHours(nowMs, zoneId)) return nowMs
        val zoned = Instant.ofEpochMilli(nowMs).atZone(zoneId)
        val endHour = quietEndMinutes / 60
        val endMin = quietEndMinutes % 60
        var candidate = zoned.withHour(endHour).withMinute(endMin).withSecond(0).withNano(0)
        if (!candidate.isAfter(zoned)) {
            candidate = candidate.plusDays(1)
        }
        return candidate.toInstant().toEpochMilli()
    }

    companion object {
        const val MINUTES_PER_DAY: Int = 24 * 60
        const val MAX_CHECK_IN_SLOTS: Int = 6
        const val DEFAULT_QUIET_START_MINUTES: Int = 23 * 60
        const val DEFAULT_QUIET_END_MINUTES: Int = 8 * 60
        const val DEFAULT_MAX_TASK_TOOL_ROUNDS: Int = 14
        const val DEFAULT_TASK_TIMEOUT_SECONDS: Int = 240
        const val DEFAULT_PROBE_TIMEOUT_SECONDS: Int = 45
        val DEFAULT_CHECK_IN_TIMES: List<Int> = listOf(9 * 60, 20 * 60)

        fun formatMinutesOfDay(minutes: Int): String {
            val clamped = minutes.coerceIn(0, MINUTES_PER_DAY - 1)
            return "%02d:%02d".format(clamped / 60, clamped % 60)
        }
    }
}

/**
 * Pure schedule math for computing next run times for [AgentTask] and periodic check-ins.
 */
object AgentScheduleCalculator {

    fun computeInitialNextRunMs(
        schedule: AgentTaskSchedule,
        nowMs: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long = when (schedule) {
        is AgentTaskSchedule.Once -> schedule.triggerAtEpochMs
        is AgentTaskSchedule.Interval -> nowMs + schedule.effectiveMinutes * 60_000L
        is AgentTaskSchedule.Daily -> nextDailyEpochMs(schedule.effectiveHour, schedule.effectiveMinute, nowMs, zoneId)
        is AgentTaskSchedule.Weekly -> nextWeeklyEpochMs(schedule.effectiveDays, schedule.effectiveHour, schedule.effectiveMinute, nowMs, zoneId)
    }

    /** Computes the next run time AFTER a run completed at [completedAtMs]. Returns null for completed one-shots. */
    fun computeNextRunAfterCompletion(
        schedule: AgentTaskSchedule,
        completedAtMs: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long? = when (schedule) {
        is AgentTaskSchedule.Once -> null
        is AgentTaskSchedule.Interval -> completedAtMs + schedule.effectiveMinutes * 60_000L
        is AgentTaskSchedule.Daily -> nextDailyEpochMs(schedule.effectiveHour, schedule.effectiveMinute, completedAtMs + 60_000L, zoneId)
        is AgentTaskSchedule.Weekly -> nextWeeklyEpochMs(schedule.effectiveDays, schedule.effectiveHour, schedule.effectiveMinute, completedAtMs + 60_000L, zoneId)
    }

    fun nextCheckInEpochMs(
        settings: AgentSettings,
        nowMs: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long? {
        val norm = settings.normalized()
        if (!norm.checkInEnabled || norm.checkInTimesMinutes.isEmpty()) return null
        val zonedNow = Instant.ofEpochMilli(nowMs).atZone(zoneId)
        val candidates = ArrayList<ZonedDateTime>(norm.checkInTimesMinutes.size * 2)
        for (dayOffset in 0L..2L) {
            val date = zonedNow.toLocalDate().plusDays(dayOffset)
            for (slotMin in norm.checkInTimesMinutes) {
                val dt = date.atTime(slotMin / 60, slotMin % 60).atZone(zoneId)
                val epochMs = dt.toInstant().toEpochMilli()
                if (epochMs > nowMs && !norm.isInQuietHours(epochMs, zoneId)) {
                    candidates.add(dt)
                }
            }
        }
        return candidates.minOfOrNull { it.toInstant().toEpochMilli() }
    }

    /**
     * Returns true if at least one configured check-in slot occurred after [lastCheckInAtMs]
     * (within the last [graceWindowMs]) and we are not currently in quiet hours.
     */
    fun isCheckInDue(
        settings: AgentSettings,
        nowMs: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        graceWindowMs: Long = CHECK_IN_GRACE_WINDOW_MS,
    ): Boolean {
        val norm = settings.normalized()
        if (!norm.checkInEnabled || norm.checkInTimesMinutes.isEmpty()) return false
        if (norm.isInQuietHours(nowMs, zoneId)) return false
        val last = norm.lastCheckInAtMs ?: 0L
        val zonedNow = Instant.ofEpochMilli(nowMs).atZone(zoneId)
        val windowStart = (nowMs - graceWindowMs).coerceAtLeast(last + 60_000L)
        for (dayOffset in -1L..0L) {
            val date: LocalDate = zonedNow.toLocalDate().plusDays(dayOffset)
            for (slotMin in norm.checkInTimesMinutes) {
                val slotMs = date.atTime(slotMin / 60, slotMin % 60).atZone(zoneId).toInstant().toEpochMilli()
                if (slotMs in windowStart..nowMs && !norm.isInQuietHours(slotMs, zoneId)) {
                    return true
                }
            }
        }
        return false
    }

    fun formatScheduleLabel(schedule: AgentTaskSchedule, zoneId: ZoneId = ZoneId.systemDefault()): String = when (schedule) {
        is AgentTaskSchedule.Once -> {
            val dt = Instant.ofEpochMilli(schedule.triggerAtEpochMs).atZone(zoneId)
            "单次 · %02d-%02d %02d:%02d".format(dt.monthValue, dt.dayOfMonth, dt.hour, dt.minute)
        }
        is AgentTaskSchedule.Interval -> {
            val mins = schedule.effectiveMinutes
            if (mins % 60 == 0 && mins >= 60) "每 ${mins / 60} 小时" else "每 $mins 分钟"
        }
        is AgentTaskSchedule.Daily -> "每天 %02d:%02d".format(schedule.effectiveHour, schedule.effectiveMinute)
        is AgentTaskSchedule.Weekly -> {
            val days = schedule.effectiveDays.joinToString("、") { isoDayLabel(it) }
            "每周$days %02d:%02d".format(schedule.effectiveHour, schedule.effectiveMinute)
        }
    }

    private fun isoDayLabel(day: Int): String = when (day) {
        1 -> "一"
        2 -> "二"
        3 -> "三"
        4 -> "四"
        5 -> "五"
        6 -> "六"
        7 -> "日"
        else -> day.toString()
    }

    private fun nextDailyEpochMs(hour: Int, minute: Int, fromMs: Long, zoneId: ZoneId): Long {
        val base = Instant.ofEpochMilli(fromMs).atZone(zoneId)
        var candidate = base.withHour(hour).withMinute(minute).withSecond(0).withNano(0)
        if (!candidate.isAfter(base)) {
            candidate = candidate.plusDays(1)
        }
        return candidate.toInstant().toEpochMilli()
    }

    private fun nextWeeklyEpochMs(daysOfWeek: List<Int>, hour: Int, minute: Int, fromMs: Long, zoneId: ZoneId): Long {
        val base = Instant.ofEpochMilli(fromMs).atZone(zoneId)
        val allowed = daysOfWeek.toSet()
        for (offset in 0L..7L) {
            val day = base.toLocalDate().plusDays(offset)
            if (day.dayOfWeek.value in allowed) {
                val candidate = day.atTime(hour, minute).atZone(zoneId)
                if (candidate.isAfter(base)) {
                    return candidate.toInstant().toEpochMilli()
                }
            }
        }
        return base.plusDays(7).withHour(hour).withMinute(minute).withSecond(0).withNano(0).toInstant().toEpochMilli()
    }

    /**
     * Returns true when a timed schedule (`Once`, `Daily`, `Weekly`) was missed by longer than
     * [graceWindowMs] (e.g. phone was offline all day), so stale briefings are skipped instead of
     * firing hours late.
     */
    fun isMissedScheduleExpired(
        schedule: AgentTaskSchedule,
        scheduledEpochMs: Long?,
        nowMs: Long,
        graceWindowMs: Long = MISSED_SCHEDULE_GRACE_MS,
    ): Boolean {
        if (scheduledEpochMs == null) return false
        if (schedule is AgentTaskSchedule.Interval) return false
        return nowMs - scheduledEpochMs > graceWindowMs
    }

    const val CHECK_IN_GRACE_WINDOW_MS: Long = 2L * 60L * 60L * 1000L
    const val MISSED_SCHEDULE_GRACE_MS: Long = 4L * 60L * 60L * 1000L
}
