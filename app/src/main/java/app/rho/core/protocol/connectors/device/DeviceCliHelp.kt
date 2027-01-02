package app.rho.core.protocol.connectors.device

import app.rho.core.protocol.cli.ConnectorExecutionContext
import app.rho.core.protocol.cli.cliPermissionTag

/**
 * Progressive-disclosure help documentation for the `device` virtual CLI connector.
 */
internal object DeviceCliHelp {

    fun root(context: ConnectorExecutionContext): String = buildString {
        appendLine("device — Local Android device capabilities")
        appendLine("  time                  [${cliPermissionTag(context, DevicePermissionIds.STATUS_READ)}] Local date, time, weekday, and timezone")
        appendLine("  status                [${cliPermissionTag(context, DevicePermissionIds.STATUS_READ)}] Time, battery, and network snapshot")
        appendLine("  alarm                 [${cliPermissionTag(context, DevicePermissionIds.ALARM_WRITE)}] Set system alarms and timers")
        appendLine("  remind                [${cliPermissionTag(context, DevicePermissionIds.REMINDER_READ)}] / [${cliPermissionTag(context, DevicePermissionIds.REMINDER_WRITE)}] Local scheduled notifications")
        appendLine("  calendar              [${cliPermissionTag(context, DevicePermissionIds.CALENDAR_READ)}] / [${cliPermissionTag(context, DevicePermissionIds.CALENDAR_WRITE)}] Read and manage calendar events")
        appendLine("  clipboard             [${cliPermissionTag(context, DevicePermissionIds.CLIPBOARD_READ)}] / [${cliPermissionTag(context, DevicePermissionIds.CLIPBOARD_WRITE)}] Read and write clipboard text")
        appendLine("  location              [${cliPermissionTag(context, DevicePermissionIds.LOCATION_READ)}] One-shot foreground coarse location")
        appendLine("  apps                  [${cliPermissionTag(context, DevicePermissionIds.APPS_READ)}] List or search launchable installed apps")
        appendLine("  open                  [${cliPermissionTag(context, DevicePermissionIds.OPEN_ACTION)}] Open apps, maps, dialer, SMS draft, share, or settings")
        append("Detailed flags and output schema: device <group> -h or device <group> <subcommand> -h")
    }

    fun group(group: String, context: ConnectorExecutionContext): String? = when (group) {
        "alarm" -> buildString {
            val tag = cliPermissionTag(context, DevicePermissionIds.ALARM_WRITE)
            appendLine("device alarm — System clock alarms and timers (confirmation required)")
            appendLine("  set      [$tag] Create an alarm in the system clock")
            appendLine("  timer    [$tag] Start a countdown timer in the system clock")
            append("Detailed flags and output schema: device alarm <subcommand> -h")
        }
        "remind" -> buildString {
            val readTag = cliPermissionTag(context, DevicePermissionIds.REMINDER_READ)
            val writeTag = cliPermissionTag(context, DevicePermissionIds.REMINDER_WRITE)
            appendLine("device remind — Local scheduled notification reminders")
            appendLine("  list     [$readTag] List pending reminders")
            appendLine("  add      [$writeTag] Schedule a notification reminder (confirmation required)")
            appendLine("  cancel   [$writeTag] Cancel a pending reminder (confirmation required)")
            append("Detailed flags and output schema: device remind <subcommand> -h")
        }
        "calendar" -> buildString {
            val readTag = cliPermissionTag(context, DevicePermissionIds.CALENDAR_READ)
            val writeTag = cliPermissionTag(context, DevicePermissionIds.CALENDAR_WRITE)
            appendLine("device calendar — System calendar query and management")
            appendLine("  list     [$readTag] List available calendars")
            appendLine("  events   [$readTag] List events in a time range")
            appendLine("  get      [$readTag] Show full details for one event")
            appendLine("  add       [$writeTag] Create an event (confirmation required; falls back to editor if write denied)")
            appendLine("  batch-add [$writeTag] Create up to 50 events from a JSON array with a single confirmation")
            appendLine("  update    [$writeTag] Update an existing event (confirmation required)")
            appendLine("  delete    [$writeTag] Delete an event (confirmation required)")
            append("Detailed flags and output schema: device calendar <subcommand> -h")
        }
        "clipboard" -> buildString {
            val readTag = cliPermissionTag(context, DevicePermissionIds.CLIPBOARD_READ)
            val writeTag = cliPermissionTag(context, DevicePermissionIds.CLIPBOARD_WRITE)
            appendLine("device clipboard — System clipboard access")
            appendLine("  read     [$readTag] Read current clipboard text (foreground only)")
            appendLine("  write    [$writeTag] Copy text to clipboard (confirmation required)")
            append("Detailed flags and output schema: device clipboard <subcommand> -h")
        }
        "open" -> buildString {
            val tag = cliPermissionTag(context, DevicePermissionIds.OPEN_ACTION)
            appendLine("device open — Cross-app intents (confirmation required)")
            appendLine("  app      [$tag] Launch an installed app by package name")
            appendLine("  uri      [$tag] Open an http(s) URL or app deep-link URI")
            appendLine("  map      [$tag] Open map app with query or coordinates")
            appendLine("  dial     [$tag] Open phone dialer with number (does not place call)")
            appendLine("  sms      [$tag] Open SMS composer draft")
            appendLine("  share    [$tag] Open system share sheet")
            appendLine("  settings [$tag] Open system or app settings screen")
            append("Detailed flags and output schema: device open <subcommand> -h")
        }
        else -> null
    }

    fun leaf(group: String, action: String? = null): String? = when (group to action) {
        "time" to null -> """
            Usage: device time [--json]
            Flags:
              --json  Output compact JSON
            JSON schema: {localTime,date,dayOfWeek,timezone,utcOffset}
        """.trimIndent()
        "status" to null -> """
            Usage: device status [--json]
            Flags:
              --json  Output compact JSON
            JSON schema: {time:{localTime,date,dayOfWeek,timezone,utcOffset},battery:{levelPercent,isCharging,chargeSource},network:{connected,transport,metered}}
        """.trimIndent()
        "location" to null -> """
            Usage: device location [--json]
            Note: Requests a single foreground coarse location only (no background tracking).
            Flags:
              --json  Output compact JSON
            JSON schema: {latitude,longitude,accuracyMeters,provider,capturedAt,ageSeconds}
        """.trimIndent()
        "alarm" to "set" -> """
            Usage: device alarm set --hour <0-23> --minute <0-59> [--label <text>] [--days <mon,tue,...>] [--skip-ui] [--json]
            Flags:
              --hour, -H <0-23>     Required hour (24-hour clock)
              --minute, -M <0-59>   Required minute
              --label, -l <text>    Optional alarm label
              --days, -d <list>     Comma-separated weekdays (mon..sun or 1..7)
              --skip-ui             Ask clock app to create without opening editor
              --json                Output compact JSON
            JSON schema: {kind,summary,skipUi}
        """.trimIndent()
        "alarm" to "timer" -> """
            Usage: device alarm timer --seconds <1..86400> [--label <text>] [--skip-ui] [--json]
            Flags:
              --seconds, -s <n>   Duration in seconds (1..86400)
              --label, -l <text>  Optional timer label
              --skip-ui           Start without opening timer UI when supported
              --json              Output compact JSON
            JSON schema: {kind,summary,skipUi}
        """.trimIndent()
        "remind" to "list" -> """
            Usage: device remind list [--json]
            Flags:
              --json  Output compact JSON
            JSON schema: {items:[{id,title,body,triggerAt,repeat,exact,createdAt}],count}
        """.trimIndent()
        "remind" to "add" -> """
            Usage: device remind add --title <text> --at <time> [--body <text>] [--repeat <none|daily|weekly>] [--json]
            Time formats: yyyy-MM-dd HH:mm, HH:mm (next occurrence if past), or +15m/+2h/+1d.
            Note: Falls back to inexact timing when exact alarm access is not granted.
            Flags:
              --title, -t <text>     Required notification title
              --at <time>            Required trigger time in future
              --body, -b <text>      Optional notification text
              --repeat, -r <mode>    none (default), daily, or weekly
              --json                 Output compact JSON
            JSON schema: {id,title,body,triggerAt,repeat,exact,createdAt}
        """.trimIndent()
        "remind" to "cancel" -> """
            Usage: device remind cancel <id> [--json]
            Flags:
              --json  Output compact JSON
            JSON schema: {ok,message,id}
        """.trimIndent()
        "calendar" to "list" -> """
            Usage: device calendar list [--json]
            Flags:
              --json  Output compact JSON
            JSON schema: {items:[{id,name,accountName,isPrimary,canWrite}],count}
        """.trimIndent()
        "calendar" to "events" -> """
            Usage: device calendar events [--from <time>] [--to <time>] [--calendar <id>] [--query <text>] [--limit <1..30>] [--json]
            Defaults: --from today 00:00, --to +7d, --limit 15.
            Flags:
              --from <time>        Start bound (yyyy-MM-dd, yyyy-MM-dd HH:mm, or +Nd)
              --to <time>          End bound
              --calendar, -c <id>  Filter to a specific calendar ID
              --query, -q <text>   Substring filter on title/location
              --limit, -n <1..30>  Max events (default 15)
              --json               Output compact JSON
            JSON schema: {items:[{id,calendarId,title,start,end,allDay,location}],count}
        """.trimIndent()
        "calendar" to "get" -> """
            Usage: device calendar get <eventId> [--json]
            Flags:
              --json  Output compact JSON
            JSON schema: {id,calendarId,calendarName,title,start,end,allDay,location,description,timezone}
        """.trimIndent()
        "calendar" to "add" -> """
            Usage: device calendar add --title <text> --start <time> [--end <time>] [--all-day] [--location <text>] [--desc <text>] [--calendar <id>] [--remind-min <0..10080>] [--json]
            Defaults: --end is start + 1 hour (or next day for --all-day).
            Flags:
              --title, -t <text>     Required event title
              --start <time>         Required start time
              --end <time>           Optional end time
              --all-day              Create an all-day event
              --location, -l <text>  Optional location
              --desc, -d <text>      Optional description
              --calendar, -c <id>    Target calendar ID (defaults to primary writable)
              --remind-min <min>     Optional reminder minutes before start
              --json                 Output compact JSON
            JSON schema: {mode,eventId,title,start,end,note}
        """.trimIndent()
        "calendar" to "batch-add" -> """
            Usage: device calendar batch-add (--events <jsonArray> | --file <workspacePath>) [--calendar <id>] [--json]
            Creates up to 50 calendar events with a single confirmation prompt.
            Item schema: {title,start,end?,allDay?,location?,desc?,calendar?,remindMin?}
            Flags:
              --events <json>      JSON array of event objects
              --file, -f <path>    Workspace path containing a JSON array of events
              --calendar, -c <id>  Default target calendar ID when item omits `calendar`
              --json               Output compact JSON summary
            JSON schema: {total,succeeded,failed,items:[{mode,eventId,title,start,end}],errors:[{index,title,error}]}
        """.trimIndent()
        "calendar" to "update" -> """
            Usage: device calendar update <eventId> [--title <text>] [--start <time>] [--end <time>] [--location <text>] [--desc <text>] [--json]
            Flags:
              --title, -t <text>     New title
              --start <time>         New start time
              --end <time>           New end time
              --location, -l <text>  New location
              --desc, -d <text>      New description
              --json                 Output compact JSON
            JSON schema: {mode,eventId,title,start,end,note}
        """.trimIndent()
        "calendar" to "delete" -> """
            Usage: device calendar delete <eventId> [--json]
            Flags:
              --json  Output compact JSON
            JSON schema: {ok,message,id}
        """.trimIndent()
        "clipboard" to "read" -> """
            Usage: device clipboard read [--json]
            Note: Android restricts background clipboard reads; works when Rho is in foreground.
            Flags:
              --json  Output compact JSON
            JSON schema: {hasText,text,truncated,totalChars,note}
        """.trimIndent()
        "clipboard" to "write" -> """
            Usage: device clipboard write <text> [--json]
            Flags:
              --json  Output compact JSON
            JSON schema: {ok,message,id}
        """.trimIndent()
        "apps" to null -> """
            Usage: device apps [query] [--limit <1..100>] [--json]
            Note: Lists launcher-visible apps (uses MAIN/LAUNCHER <queries>, not QUERY_ALL_PACKAGES).
            Flags:
              --query, -q <text>    Filter by app name or package name
              --limit, -n <1..100>  Max apps (default 30)
              --json                Output compact JSON
            JSON schema: {items:[{label,packageName}],count}
        """.trimIndent()
        "open" to "app" -> """
            Usage: device open app <packageName> [--json]
            Flags:
              --json  Output compact JSON
            JSON schema: {ok,message,id}
        """.trimIndent()
        "open" to "uri" -> """
            Usage: device open uri <uri> [--package <pkg>] [--json]
            Note: Supports http(s) URLs and app deep links (e.g. bilibili://video/BV...). Blocks file, content, intent, data, and javascript schemes.
            Flags:
              --package, -p <pkg>  Restrict handler to a specific package name
              --json               Output compact JSON
            JSON schema: {ok,message,id}
        """.trimIndent()
        "open" to "map" -> """
            Usage: device open map [--query <text>] [--lat <lat> --lon <lon>] [--label <text>] [--json]
            Flags:
              --query, -q <text>  Search text or address
              --lat <double>      Latitude
              --lon <double>      Longitude
              --label, -l <text>  Pin label for coordinates
              --json              Output compact JSON
            JSON schema: {ok,message,id}
        """.trimIndent()
        "open" to "dial" -> """
            Usage: device open dial <phone> [--json]
            Note: Opens the dialer pre-filled; does not place a call directly.
            Flags:
              --json  Output compact JSON
            JSON schema: {ok,message,id}
        """.trimIndent()
        "open" to "sms" -> """
            Usage: device open sms <phone> [--body <text>] [--json]
            Note: Opens the SMS app draft; does not send automatically.
            Flags:
              --body, -b <text>  Optional draft message text
              --json             Output compact JSON
            JSON schema: {ok,message,id}
        """.trimIndent()
        "open" to "share" -> """
            Usage: device open share <text> [--title <text>] [--json]
            Flags:
              --title, -t <text>  Optional share sheet title
              --json              Output compact JSON
            JSON schema: {ok,message,id}
        """.trimIndent()
        "open" to "settings" -> """
            Usage: device open settings [wifi|bluetooth|location|notifications|alarms|app] [--json]
            Default target: app.
            Flags:
              --json  Output compact JSON
            JSON schema: {ok,message,id}
        """.trimIndent()
        else -> null
    }
}
