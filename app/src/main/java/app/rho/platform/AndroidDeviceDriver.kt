package app.rho.platform

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.Settings
import androidx.core.content.ContextCompat
import app.rho.core.protocol.connectors.device.AlarmActionResult
import app.rho.core.protocol.connectors.device.CalendarAccountInfo
import app.rho.core.protocol.connectors.device.CalendarEventDetail
import app.rho.core.protocol.connectors.device.CalendarEventSummary
import app.rho.core.protocol.connectors.device.CalendarWriteResult
import app.rho.core.protocol.connectors.device.ClipboardReadResult
import app.rho.core.protocol.connectors.device.CoarseLocationInfo
import app.rho.core.protocol.connectors.device.DeviceBatteryInfo
import app.rho.core.protocol.connectors.device.DeviceDriver
import app.rho.core.protocol.connectors.device.DeviceNetworkInfo
import app.rho.core.protocol.connectors.device.DeviceOsPermission
import app.rho.core.protocol.connectors.device.DevicePermissionGrantState
import app.rho.core.protocol.connectors.device.DevicePermissionStatus
import app.rho.core.protocol.connectors.device.DeviceStatusSnapshot
import app.rho.core.protocol.connectors.device.DeviceTimeInfo
import app.rho.core.protocol.connectors.device.DeviceTimeParser
import app.rho.core.protocol.connectors.device.InstalledAppInfo
import app.rho.core.protocol.connectors.device.ReminderRepeat
import app.rho.core.protocol.connectors.device.ScheduledReminder
import kotlinx.coroutines.suspendCancellableCoroutine
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

/**
 * Android implementation of [DeviceDriver].
 */
internal class AndroidDeviceDriver(
    private val appContext: Context,
) : DeviceDriver {

    private val reminderStore = ReminderStore(appContext)

    override fun permissionStatuses(): List<DevicePermissionStatus> =
        DeviceOsPermission.entries.map { perm ->
            val state = when (perm) {
                DeviceOsPermission.NOTIFICATIONS -> if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    DevicePermissionGrantState.NOT_REQUIRED
                } else if (hasPermission(Manifest.permission.POST_NOTIFICATIONS)) {
                    DevicePermissionGrantState.GRANTED
                } else {
                    DevicePermissionGrantState.DENIED
                }
                DeviceOsPermission.EXACT_ALARM -> if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                    DevicePermissionGrantState.NOT_REQUIRED
                } else if (ReminderStore.canScheduleExact(appContext)) {
                    DevicePermissionGrantState.GRANTED
                } else {
                    DevicePermissionGrantState.DENIED
                }
                DeviceOsPermission.CALENDAR_READ -> grantState(Manifest.permission.READ_CALENDAR)
                DeviceOsPermission.CALENDAR_WRITE -> grantState(Manifest.permission.WRITE_CALENDAR)
                DeviceOsPermission.LOCATION_COARSE -> grantState(Manifest.permission.ACCESS_COARSE_LOCATION)
            }
            DevicePermissionStatus(perm, state)
        }

    override fun isGranted(permission: DeviceOsPermission): Boolean =
        permissionStatuses().firstOrNull { it.permission == permission }?.isGrantedOrNotRequired == true

    private fun grantState(androidPermission: String): DevicePermissionGrantState =
        if (hasPermission(androidPermission)) DevicePermissionGrantState.GRANTED else DevicePermissionGrantState.DENIED

    private fun hasPermission(androidPermission: String): Boolean =
        ContextCompat.checkSelfPermission(appContext, androidPermission) == PackageManager.PERMISSION_GRANTED

    override fun getTimeInfo(): DeviceTimeInfo {
        val now = ZonedDateTime.now()
        return DeviceTimeInfo(
            localTime = now.format(TIME_FORMATTER),
            date = now.toLocalDate().toString(),
            dayOfWeek = now.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH),
            timezone = now.zone.id,
            utcOffset = now.offset.id,
        )
    }

    override fun getStatusSnapshot(): DeviceStatusSnapshot = DeviceStatusSnapshot(
        time = getTimeInfo(),
        battery = readBattery(),
        network = readNetwork(),
    )

    private fun readBattery(): DeviceBatteryInfo {
        val intent = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return DeviceBatteryInfo(-1, false, "unknown")
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        val source = when (plugged) {
            BatteryManager.BATTERY_PLUGGED_AC -> "ac"
            BatteryManager.BATTERY_PLUGGED_USB -> "usb"
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "wireless"
            else -> if (charging) "other" else "none"
        }
        return DeviceBatteryInfo(pct, charging, source)
    }

    private fun readNetwork(): DeviceNetworkInfo {
        val cm = appContext.getSystemService(ConnectivityManager::class.java)
            ?: return DeviceNetworkInfo(false, "none", false)
        val network = cm.activeNetwork ?: return DeviceNetworkInfo(false, "none", false)
        val caps = cm.getNetworkCapabilities(network) ?: return DeviceNetworkInfo(false, "none", false)
        val transport = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
            else -> "other"
        }
        val metered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        return DeviceNetworkInfo(connected = true, transport = transport, metered = metered)
    }

    override fun setAlarm(
        hour: Int,
        minute: Int,
        label: String?,
        days: List<Int>,
        skipUi: Boolean,
    ): Result<AlarmActionResult> = runCatching {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            if (!label.isNullOrBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label)
            if (days.isNotEmpty()) putIntegerArrayListExtra(AlarmClock.EXTRA_DAYS, ArrayList(days))
            putExtra(AlarmClock.EXTRA_SKIP_UI, skipUi)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(intent)
        val hhmm = "%02d:%02d".format(hour, minute)
        val labelPart = label?.let { " ($it)" }.orEmpty()
        AlarmActionResult("alarm", "Alarm requested for $hhmm$labelPart.", skipUi)
    }

    override fun setTimer(seconds: Int, label: String?, skipUi: Boolean): Result<AlarmActionResult> = runCatching {
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            if (!label.isNullOrBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, skipUi)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(intent)
        val labelPart = label?.let { " ($it)" }.orEmpty()
        AlarmActionResult("timer", "Timer requested for ${seconds}s$labelPart.", skipUi)
    }

    override fun listReminders(): List<ScheduledReminder> = reminderStore.loadAll()

    override fun scheduleReminder(
        title: String,
        body: String,
        triggerAtEpochMs: Long,
        repeat: ReminderRepeat,
    ): Result<ScheduledReminder> = runCatching {
        val id = UUID.randomUUID().toString().take(8)
        val draft = ScheduledReminder(
            id = id,
            title = title,
            body = body,
            triggerAtEpochMs = triggerAtEpochMs,
            repeat = repeat.cliName,
            exact = ReminderStore.canScheduleExact(appContext),
            createdAtEpochMs = System.currentTimeMillis(),
        )
        val usedExact = ReminderStore.scheduleAlarm(appContext, draft)
        val finalReminder = draft.copy(exact = usedExact)
        reminderStore.upsert(finalReminder)
        finalReminder
    }

    override fun cancelReminder(id: String): Result<Boolean> = runCatching {
        ReminderStore.cancelAlarm(appContext, id)
        reminderStore.remove(id) != null
    }

    override fun listCalendars(): Result<List<CalendarAccountInfo>> =
        AndroidDeviceCalendarHelper.listCalendars(appContext)

    override fun listCalendarEvents(
        fromEpochMs: Long,
        toEpochMs: Long,
        calendarId: Long?,
        query: String?,
        limit: Int,
    ): Result<List<CalendarEventSummary>> =
        AndroidDeviceCalendarHelper.listEvents(appContext, fromEpochMs, toEpochMs, calendarId, query, limit)

    override fun getCalendarEvent(eventId: Long): Result<CalendarEventDetail?> =
        AndroidDeviceCalendarHelper.getEvent(appContext, eventId)

    override fun createCalendarEvent(
        title: String,
        startEpochMs: Long,
        endEpochMs: Long,
        allDay: Boolean,
        location: String?,
        description: String?,
        calendarId: Long?,
        reminderMinutes: Int?,
    ): Result<CalendarWriteResult> = AndroidDeviceCalendarHelper.createEvent(
        appContext,
        AndroidDeviceCalendarHelper.CalendarEventCreateParams(
            title = title,
            startEpochMs = startEpochMs,
            endEpochMs = endEpochMs,
            allDay = allDay,
            location = location,
            description = description,
            calendarId = calendarId,
            reminderMinutes = reminderMinutes,
        ),
    )

    override fun updateCalendarEvent(
        eventId: Long,
        title: String?,
        startEpochMs: Long?,
        endEpochMs: Long?,
        location: String?,
        description: String?,
    ): Result<CalendarWriteResult> = AndroidDeviceCalendarHelper.updateEvent(
        appContext, eventId, title, startEpochMs, endEpochMs, location, description,
    )

    override fun deleteCalendarEvent(eventId: Long): Result<Boolean> =
        AndroidDeviceCalendarHelper.deleteEvent(appContext, eventId)

    override fun openCalendarInsertFallback(
        title: String,
        startEpochMs: Long,
        endEpochMs: Long,
        allDay: Boolean,
        location: String?,
        description: String?,
    ): Result<CalendarWriteResult> = AndroidDeviceCalendarHelper.openInsertFallback(
        appContext, title, startEpochMs, endEpochMs, allDay, location, description,
    )

    override fun readClipboard(): Result<ClipboardReadResult> = runOnMainThread {
        runCatching {
            val cm = appContext.getSystemService(ClipboardManager::class.java)
                ?: return@runCatching ClipboardReadResult(false, note = "Clipboard service unavailable.")
            if (!cm.hasPrimaryClip()) {
                return@runCatching ClipboardReadResult(
                    hasText = false,
                    note = "Clipboard is empty or blocked because Rho is not in the foreground.",
                )
            }
            val clip = cm.primaryClip
            val text = clip?.getItemAt(0)?.coerceToText(appContext)?.toString().orEmpty()
            if (text.isEmpty()) {
                return@runCatching ClipboardReadResult(false, note = "Clipboard does not contain readable text.")
            }
            val truncated = text.length > MAX_CLIPBOARD_CHARS
            ClipboardReadResult(
                hasText = true,
                text = if (truncated) text.take(MAX_CLIPBOARD_CHARS) else text,
                truncated = truncated,
                totalChars = text.length,
            )
        }
    }

    override fun writeClipboard(text: String): Result<Unit> = runOnMainThread {
        runCatching {
            val cm = appContext.getSystemService(ClipboardManager::class.java)
                ?: throw IllegalStateException("Clipboard service unavailable.")
            cm.setPrimaryClip(ClipData.newPlainText("Rho", text))
        }
    }

    private fun <T> runOnMainThread(block: () -> Result<T>): Result<T> {
        val mainLooper = Looper.getMainLooper()
        if (Looper.myLooper() == mainLooper) return block()
        val outcome = AtomicReference<Result<T>>()
        val latch = CountDownLatch(1)
        val posted = Handler(mainLooper).post {
            try {
                outcome.set(block())
            } finally {
                latch.countDown()
            }
        }
        if (!posted) return Result.failure(IllegalStateException("Unable to dispatch clipboard operation to main thread."))
        return try {
            if (!latch.await(3, TimeUnit.SECONDS)) {
                Result.failure(IllegalStateException("Timed out waiting for clipboard access."))
            } else {
                outcome.get() ?: Result.failure(IllegalStateException("Clipboard operation returned no result."))
            }
        } catch (ie: InterruptedException) {
            Thread.currentThread().interrupt()
            Result.failure(ie)
        }
    }

    @SuppressLint("MissingPermission")
    override suspend fun getCoarseLocation(): Result<CoarseLocationInfo> {
        if (!hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION)) {
            return Result.failure(SecurityException("ACCESS_COARSE_LOCATION not granted."))
        }
        val lm = appContext.getSystemService(LocationManager::class.java)
            ?: return Result.failure(IllegalStateException("Location service unavailable."))
        val provider = when {
            lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            lm.isProviderEnabled(LocationManager.PASSIVE_PROVIDER) -> LocationManager.PASSIVE_PROVIDER
            else -> return Result.failure(IllegalStateException("No coarse location provider is enabled."))
        }

        val location: Location? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            suspendCancellableCoroutine { cont ->
                val signal = CancellationSignal()
                cont.invokeOnCancellation { signal.cancel() }
                try {
                    lm.getCurrentLocation(provider, signal, appContext.mainExecutor) { loc ->
                        if (cont.isActive) cont.resume(loc ?: lm.getLastKnownLocation(provider))
                    }
                } catch (_: Throwable) {
                    if (cont.isActive) cont.resume(lm.getLastKnownLocation(provider))
                }
            }
        } else {
            lm.getLastKnownLocation(provider)
        }

        val resolved = location
            ?: return Result.failure(IllegalStateException("Unable to obtain a coarse location fix right now."))
        val ageSec = ((System.currentTimeMillis() - resolved.time).coerceAtLeast(0L)) / 1000L
        return Result.success(
            CoarseLocationInfo(
                latitude = resolved.latitude,
                longitude = resolved.longitude,
                accuracyMeters = resolved.accuracy,
                provider = resolved.provider ?: provider,
                capturedAt = DeviceTimeParser.formatEpochMs(resolved.time),
                ageSeconds = ageSec,
            )
        )
    }

    override fun listInstalledApps(query: String?, limit: Int): Result<List<InstalledAppInfo>> = runCatching {
        val pm = appContext.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolves = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
        }
        val needle = query?.trim()?.takeIf { it.isNotEmpty() }?.lowercase()
        val byPkg = LinkedHashMap<String, InstalledAppInfo>()
        for (ri in resolves) {
            val pkg = ri.activityInfo?.packageName ?: continue
            if (pkg in byPkg) continue
            val label = ri.loadLabel(pm).toString().ifBlank { pkg }
            if (needle != null && !label.lowercase().contains(needle) && !pkg.lowercase().contains(needle)) {
                continue
            }
            byPkg[pkg] = InstalledAppInfo(label = label, packageName = pkg)
        }
        byPkg.values
            .sortedBy { it.label.lowercase() }
            .take(limit)
    }

    override fun openApp(packageName: String): Result<String> = runCatching {
        val launchIntent = appContext.packageManager.getLaunchIntentForPackage(packageName)
            ?: throw IllegalArgumentException("App \"$packageName\" is not installed or has no launchable activity.")
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        appContext.startActivity(launchIntent)
        "Opened app $packageName."
    }

    override fun openUri(uri: String, packageName: String?): Result<String> = runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (!packageName.isNullOrBlank()) setPackage(packageName)
        }
        appContext.startActivity(intent)
        if (!packageName.isNullOrBlank()) "Opened URI with $packageName: $uri" else "Opened URI: $uri"
    }

    override fun openMap(query: String?, latitude: Double?, longitude: Double?, label: String?): Result<String> = runCatching {
        val uri = when {
            latitude != null && longitude != null -> {
                val encodedLabel = Uri.encode(label ?: "$latitude,$longitude")
                Uri.parse("geo:$latitude,$longitude?q=$latitude,$longitude($encodedLabel)")
            }
            !query.isNullOrBlank() -> Uri.parse("geo:0,0?q=${Uri.encode(query)}")
            else -> throw IllegalArgumentException("Missing map query or coordinates.")
        }
        appContext.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        "Opened map app."
    }

    override fun openDialer(phone: String): Result<String> = runCatching {
        val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(phone)}")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(intent)
        "Opened dialer for $phone."
    }

    override fun openSmsDraft(phone: String, body: String?): Result<String> = runCatching {
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(phone)}")).apply {
            if (!body.isNullOrEmpty()) putExtra("sms_body", body)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(intent)
        "Opened SMS draft for $phone."
    }

    override fun shareText(text: String, title: String?): Result<String> = runCatching {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        val chooser = Intent.createChooser(send, title ?: "分享内容").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(chooser)
        "Opened share sheet."
    }

    override fun openSettings(target: String): Result<String> = runCatching {
        val action = when (target.lowercase()) {
            "wifi" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "location" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "notifications" -> Settings.ACTION_APP_NOTIFICATION_SETTINGS
            "alarms" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM
            } else {
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS
            }
            "app" -> Settings.ACTION_APPLICATION_DETAILS_SETTINGS
            else -> throw IllegalArgumentException("Unknown settings target \"$target\". Use wifi, bluetooth, location, notifications, alarms, or app.")
        }
        val intent = Intent(action).apply {
            when (action) {
                Settings.ACTION_APP_NOTIFICATION_SETTINGS -> putExtra(Settings.EXTRA_APP_PACKAGE, appContext.packageName)
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                -> data = Uri.parse("package:${appContext.packageName}")
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(intent)
        "Opened settings: $target."
    }

    override fun openExactAlarmSettings() {
        openSettings("alarms")
    }

    override fun openAppPermissionSettings() {
        openSettings("app")
    }

    companion object {
        private val TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        private const val MAX_CLIPBOARD_CHARS = 4_000
    }
}
