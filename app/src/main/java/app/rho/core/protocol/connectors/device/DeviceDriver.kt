package app.rho.core.protocol.connectors.device

/**
 * Pure Kotlin bridge to Android device capabilities so `DeviceConnector` stays fully testable
 * and decoupled from Android Framework classes.
 */
interface DeviceDriver {
    fun permissionStatuses(): List<DevicePermissionStatus>
    fun isGranted(permission: DeviceOsPermission): Boolean

    fun getTimeInfo(): DeviceTimeInfo
    fun getStatusSnapshot(): DeviceStatusSnapshot

    fun setAlarm(
        hour: Int,
        minute: Int,
        label: String?,
        days: List<Int>,
        skipUi: Boolean,
    ): Result<AlarmActionResult>

    fun setTimer(
        seconds: Int,
        label: String?,
        skipUi: Boolean,
    ): Result<AlarmActionResult>

    fun listReminders(): List<ScheduledReminder>
    fun scheduleReminder(
        title: String,
        body: String,
        triggerAtEpochMs: Long,
        repeat: ReminderRepeat,
    ): Result<ScheduledReminder>

    fun cancelReminder(id: String): Result<Boolean>

    fun listCalendars(): Result<List<CalendarAccountInfo>>
    fun listCalendarEvents(
        fromEpochMs: Long,
        toEpochMs: Long,
        calendarId: Long?,
        query: String?,
        limit: Int,
    ): Result<List<CalendarEventSummary>>

    fun getCalendarEvent(eventId: Long): Result<CalendarEventDetail?>
    fun createCalendarEvent(
        title: String,
        startEpochMs: Long,
        endEpochMs: Long,
        allDay: Boolean,
        location: String?,
        description: String?,
        calendarId: Long?,
        reminderMinutes: Int?,
    ): Result<CalendarWriteResult>

    fun updateCalendarEvent(
        eventId: Long,
        title: String?,
        startEpochMs: Long?,
        endEpochMs: Long?,
        location: String?,
        description: String?,
    ): Result<CalendarWriteResult>

    fun deleteCalendarEvent(eventId: Long): Result<Boolean>

    fun openCalendarInsertFallback(
        title: String,
        startEpochMs: Long,
        endEpochMs: Long,
        allDay: Boolean,
        location: String?,
        description: String?,
    ): Result<CalendarWriteResult>

    fun readClipboard(): Result<ClipboardReadResult>
    fun writeClipboard(text: String): Result<Unit>

    suspend fun getCoarseLocation(): Result<CoarseLocationInfo>

    fun listInstalledApps(query: String?, limit: Int): Result<List<InstalledAppInfo>>
    fun openApp(packageName: String): Result<String>
    fun openUri(uri: String, packageName: String?): Result<String>
    fun openMap(query: String?, latitude: Double?, longitude: Double?, label: String?): Result<String>
    fun openDialer(phone: String): Result<String>
    fun openSmsDraft(phone: String, body: String?): Result<String>
    fun shareText(text: String, title: String?): Result<String>
    fun openSettings(target: String): Result<String>

    fun openExactAlarmSettings() {}
    fun openAppPermissionSettings() {}
}

/**
 * Safe fallback used when no Android [DeviceDriver] is injected (e.g. headless unit tests).
 */
object UnavailableDeviceDriver : DeviceDriver {
    private val err = IllegalStateException("Android device runtime is not available.")

    override fun permissionStatuses(): List<DevicePermissionStatus> =
        DeviceOsPermission.entries.map { DevicePermissionStatus(it, DevicePermissionGrantState.DENIED) }

    override fun isGranted(permission: DeviceOsPermission): Boolean = false
    override fun getTimeInfo(): DeviceTimeInfo = DeviceTimeInfo("", "", "", "", "")
    override fun getStatusSnapshot(): DeviceStatusSnapshot = DeviceStatusSnapshot(
        getTimeInfo(),
        DeviceBatteryInfo(-1, false, "unknown"),
        DeviceNetworkInfo(false, "none", false),
    )

    override fun setAlarm(hour: Int, minute: Int, label: String?, days: List<Int>, skipUi: Boolean) = Result.failure<AlarmActionResult>(err)
    override fun setTimer(seconds: Int, label: String?, skipUi: Boolean) = Result.failure<AlarmActionResult>(err)
    override fun listReminders(): List<ScheduledReminder> = emptyList()
    override fun scheduleReminder(title: String, body: String, triggerAtEpochMs: Long, repeat: ReminderRepeat) = Result.failure<ScheduledReminder>(err)
    override fun cancelReminder(id: String) = Result.failure<Boolean>(err)
    override fun listCalendars() = Result.failure<List<CalendarAccountInfo>>(err)
    override fun listCalendarEvents(fromEpochMs: Long, toEpochMs: Long, calendarId: Long?, query: String?, limit: Int) = Result.failure<List<CalendarEventSummary>>(err)
    override fun getCalendarEvent(eventId: Long) = Result.failure<CalendarEventDetail?>(err)
    override fun createCalendarEvent(title: String, startEpochMs: Long, endEpochMs: Long, allDay: Boolean, location: String?, description: String?, calendarId: Long?, reminderMinutes: Int?) = Result.failure<CalendarWriteResult>(err)
    override fun updateCalendarEvent(eventId: Long, title: String?, startEpochMs: Long?, endEpochMs: Long?, location: String?, description: String?) = Result.failure<CalendarWriteResult>(err)
    override fun deleteCalendarEvent(eventId: Long) = Result.failure<Boolean>(err)
    override fun openCalendarInsertFallback(title: String, startEpochMs: Long, endEpochMs: Long, allDay: Boolean, location: String?, description: String?) = Result.failure<CalendarWriteResult>(err)
    override fun readClipboard() = Result.failure<ClipboardReadResult>(err)
    override fun writeClipboard(text: String) = Result.failure<Unit>(err)
    override suspend fun getCoarseLocation() = Result.failure<CoarseLocationInfo>(err)
    override fun listInstalledApps(query: String?, limit: Int) = Result.failure<List<InstalledAppInfo>>(err)
    override fun openApp(packageName: String) = Result.failure<String>(err)
    override fun openUri(uri: String, packageName: String?) = Result.failure<String>(err)
    override fun openMap(query: String?, latitude: Double?, longitude: Double?, label: String?) = Result.failure<String>(err)
    override fun openDialer(phone: String) = Result.failure<String>(err)
    override fun openSmsDraft(phone: String, body: String?) = Result.failure<String>(err)
    override fun shareText(text: String, title: String?) = Result.failure<String>(err)
    override fun openSettings(target: String) = Result.failure<String>(err)
}
