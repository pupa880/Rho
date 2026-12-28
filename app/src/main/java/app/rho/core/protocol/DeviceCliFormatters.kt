package app.rho.core.protocol

import java.util.Locale

internal object DeviceCliFormatters {

    fun formatTime(info: DeviceTimeInfo): String =
        "${info.localTime} (${info.dayOfWeek}, ${info.timezone} UTC${info.utcOffset})"

    fun formatStatus(snapshot: DeviceStatusSnapshot): String = buildString {
        appendLine("Time: ${formatTime(snapshot.time)}")
        val batteryText = if (snapshot.battery.levelPercent >= 0) {
            val charge = if (snapshot.battery.isCharging) "charging (${snapshot.battery.chargeSource})" else "discharging"
            "${snapshot.battery.levelPercent}%, $charge"
        } else {
            "unavailable"
        }
        appendLine("Battery: $batteryText")
        val net = snapshot.network
        val netText = if (net.connected) {
            val meter = if (net.metered) "metered" else "unmetered"
            "connected (${net.transport}, $meter)"
        } else {
            "disconnected"
        }
        append("Network: $netText")
    }

    fun formatReminders(items: List<ScheduledReminderView>): String {
        if (items.isEmpty()) return "No pending reminders."
        return buildString {
            appendLine("Pending reminders (${items.size}):")
            for (item in items) {
                val mode = if (item.exact) "exact" else "inexact"
                val repeat = if (item.repeat != "none") ", ${item.repeat}" else ""
                append("  [${item.id}] ${item.triggerAt} ($mode$repeat) — ${item.title}")
                if (item.body.isNotBlank()) append(": ${item.body}")
                appendLine()
            }
        }.trimEnd()
    }

    fun formatReminderView(r: ScheduledReminderView): String = buildString {
        appendLine("Reminder scheduled: ${r.title}")
        appendLine("  ID: ${r.id}")
        appendLine("  At: ${r.triggerAt} (${r.repeat}, ${if (r.exact) "exact" else "inexact - may drift by a few minutes"})")
        if (r.body.isNotBlank()) appendLine("  Body: ${r.body}")
    }.trimEnd()

    fun formatCalendars(items: List<CalendarAccountInfo>): String {
        if (items.isEmpty()) return "No calendars found."
        return buildString {
            appendLine("Calendars (${items.size}):")
            for (cal in items) {
                val tags = buildList {
                    if (cal.isPrimary) add("primary")
                    add(if (cal.canWrite) "writable" else "read-only")
                }.joinToString(", ")
                val acct = cal.accountName.takeIf { it.isNotBlank() }?.let { " <$it>" }.orEmpty()
                appendLine("  [${cal.id}] ${cal.name}$acct ($tags)")
            }
        }.trimEnd()
    }

    fun formatEvents(items: List<CalendarEventSummary>): String {
        if (items.isEmpty()) return "No events found in this time range."
        return buildString {
            appendLine("Events (${items.size}):")
            for (ev in items) {
                val whenStr = if (ev.allDay) "${ev.start.take(10)} (all-day)" else "${ev.start} – ${ev.end}"
                append("  [${ev.id}] $whenStr — ${ev.title}")
                if (ev.location.isNotBlank()) append(" @ ${ev.location}")
                appendLine()
            }
        }.trimEnd()
    }

    fun formatEventDetail(ev: CalendarEventDetail): String = buildString {
        appendLine("${ev.title} [id=${ev.id}]")
        if (ev.calendarName.isNotBlank()) appendLine("  Calendar: ${ev.calendarName} (${ev.calendarId})")
        val whenStr = if (ev.allDay) "${ev.start.take(10)} – ${ev.end.take(10)} (all-day)" else "${ev.start} – ${ev.end}"
        appendLine("  Time: $whenStr${ev.timezone.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()}")
        if (ev.location.isNotBlank()) appendLine("  Location: ${ev.location}")
        if (ev.description.isNotBlank()) appendLine("  Description: ${ev.description}")
    }.trimEnd()

    fun formatCalendarWrite(result: CalendarWriteResult): String = buildString {
        val action = if (result.mode == "intent_fallback") {
            "Opened system calendar editor (manual save required)"
        } else {
            "Calendar event saved${result.eventId?.let { " [id=$it]" }.orEmpty()}"
        }
        appendLine(action)
        appendLine("  Title: ${result.title}")
        append("  Time: ${result.start} – ${result.end}")
        if (result.note.isNotBlank()) {
            appendLine()
            append("  Note: ${result.note}")
        }
    }

    fun formatClipboard(result: ClipboardReadResult): String {
        if (!result.hasText) {
            return if (result.note.isNotBlank()) result.note else "Clipboard is empty."
        }
        return buildString {
            append(result.text)
            if (result.truncated) {
                append("\n\n[Truncated at ${result.text.length} chars (total ${result.totalChars} chars).]")
            }
            if (result.note.isNotBlank()) {
                append("\n(${result.note})")
            }
        }
    }

    fun formatContacts(items: List<ContactSummary>): String {
        if (items.isEmpty()) return "No matching contacts."
        return buildString {
            appendLine("Contacts (${items.size}):")
            for (c in items) {
                val details = buildList {
                    if (c.phones.isNotEmpty()) add("tel: ${c.phones.joinToString(", ")}")
                    if (c.emails.isNotEmpty()) add("email: ${c.emails.joinToString(", ")}")
                }.joinToString(" | ")
                appendLine("  [${c.id}] ${c.displayName}${if (details.isNotEmpty()) " — $details" else ""}")
            }
        }.trimEnd()
    }

    fun formatLocation(info: CoarseLocationInfo): String = buildString {
        appendLine(
            String.format(
                Locale.US,
                "Coarse location: %.5f, %.5f (±%.0fm)",
                info.latitude,
                info.longitude,
                info.accuracyMeters,
            )
        )
        append("  Provider: ${info.provider}, captured ${info.capturedAt} (${info.ageSeconds}s ago)")
    }

    fun toReminderView(r: ScheduledReminder): ScheduledReminderView = ScheduledReminderView(
        id = r.id,
        title = r.title,
        body = r.body,
        triggerAt = DeviceTimeParser.formatEpochMs(r.triggerAtEpochMs),
        repeat = r.repeat,
        exact = r.exact,
        createdAt = DeviceTimeParser.formatEpochMs(r.createdAtEpochMs),
        triggerAtEpochMs = r.triggerAtEpochMs,
    )
}
