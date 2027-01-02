package app.rho.core

import app.rho.core.model.ConnectorConfig
import app.rho.core.model.ConnectorId
import app.rho.core.protocol.connectors.device.AlarmActionResult
import app.rho.core.protocol.connectors.device.CalendarAccountInfo
import app.rho.core.protocol.connectors.device.CalendarEventDetail
import app.rho.core.protocol.connectors.device.CalendarEventSummary
import app.rho.core.protocol.connectors.device.CalendarWriteResult
import app.rho.core.protocol.cli.CliErrorCode
import app.rho.core.protocol.connectors.device.ClipboardReadResult
import app.rho.core.protocol.connectors.device.CoarseLocationInfo
import app.rho.core.protocol.cli.ConnectorExecutionContext
import app.rho.core.protocol.connectors.device.DeviceBatteryInfo
import app.rho.core.protocol.connectors.device.DeviceApprovalScopes
import app.rho.core.protocol.connectors.device.DeviceConnector
import app.rho.core.protocol.connectors.device.DeviceDriver
import app.rho.core.protocol.connectors.device.DeviceInteractionGate
import app.rho.core.protocol.connectors.device.DeviceNetworkInfo
import app.rho.core.protocol.connectors.device.DeviceOsPermission
import app.rho.core.protocol.connectors.device.DevicePendingPrompt
import app.rho.core.protocol.connectors.device.DevicePermissionGrantState
import app.rho.core.protocol.connectors.device.DevicePermissionIds
import app.rho.core.protocol.connectors.device.DevicePermissionStatus
import app.rho.core.protocol.connectors.device.DeviceStatusSnapshot
import app.rho.core.protocol.connectors.device.DeviceTimeInfo
import app.rho.core.protocol.connectors.device.DeviceTimeParser
import app.rho.core.protocol.connectors.device.InstalledAppInfo
import app.rho.core.protocol.connectors.device.ReminderRepeat
import app.rho.core.protocol.connectors.device.ScheduledReminder
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class DeviceConnectorTest {

    private val zone = ZoneId.of("Asia/Shanghai")
    private val fixedNowMs = LocalDateTime.of(2026, 12, 28, 10, 0).atZone(zone).toInstant().toEpochMilli()

    private class FakeDeviceDriver : DeviceDriver {
        val granted = mutableSetOf<DeviceOsPermission>()
        val reminders = mutableListOf<ScheduledReminder>()
        var nextReminderExact = true
        var lastCalendarMode: String? = null
        var lastClipboardWrite: String? = null
        var lastOpenedDial: String? = null
        var lastOpenedApp: String? = null
        var lastOpenedUri: Pair<String, String?>? = null

        override fun permissionStatuses(): List<DevicePermissionStatus> =
            DeviceOsPermission.entries.map {
                DevicePermissionStatus(
                    it,
                    if (it in granted) DevicePermissionGrantState.GRANTED else DevicePermissionGrantState.DENIED,
                )
            }

        override fun isGranted(permission: DeviceOsPermission): Boolean = permission in granted

        override fun getTimeInfo(): DeviceTimeInfo = DeviceTimeInfo(
            localTime = "2026-12-28 10:00:00",
            date = "2026-12-28",
            dayOfWeek = "Monday",
            timezone = "Asia/Shanghai",
            utcOffset = "+08:00",
        )

        override fun getStatusSnapshot(): DeviceStatusSnapshot = DeviceStatusSnapshot(
            time = getTimeInfo(),
            battery = DeviceBatteryInfo(82, true, "usb"),
            network = DeviceNetworkInfo(true, "wifi", false),
        )

        override fun setAlarm(hour: Int, minute: Int, label: String?, days: List<Int>, skipUi: Boolean) =
            Result.success(AlarmActionResult("alarm", "Alarm requested for %02d:%02d.".format(hour, minute), skipUi))

        override fun setTimer(seconds: Int, label: String?, skipUi: Boolean) =
            Result.success(AlarmActionResult("timer", "Timer requested for ${seconds}s.", skipUi))

        override fun listReminders(): List<ScheduledReminder> = reminders.toList()

        private var nextReminderSeq = 1

        override fun scheduleReminder(title: String, body: String, triggerAtEpochMs: Long, repeat: ReminderRepeat): Result<ScheduledReminder> {
            val saved = ScheduledReminder("r${nextReminderSeq++}", title, body, triggerAtEpochMs, repeat.cliName, nextReminderExact, 0L)
            reminders.add(saved)
            return Result.success(saved)
        }

        override fun cancelReminder(id: String): Result<Boolean> =
            Result.success(reminders.removeAll { it.id == id })

        override fun listCalendars() = Result.success(
            listOf(CalendarAccountInfo(1L, "Personal", "me@example.com", isPrimary = true, canWrite = true))
        )

        override fun listCalendarEvents(fromEpochMs: Long, toEpochMs: Long, calendarId: Long?, query: String?, limit: Int) =
            Result.success(listOf(CalendarEventSummary(10L, 1L, "Standup", "2026-12-28 11:00", "2026-12-28 11:30")))

        override fun getCalendarEvent(eventId: Long) =
            Result.success(CalendarEventDetail(eventId, 1L, "Personal", "Standup", "2026-12-28 11:00", "2026-12-28 11:30"))

        override fun createCalendarEvent(
            title: String,
            startEpochMs: Long,
            endEpochMs: Long,
            allDay: Boolean,
            location: String?,
            description: String?,
            calendarId: Long?,
            reminderMinutes: Int?,
        ): Result<CalendarWriteResult> {
            lastCalendarMode = "direct"
            return Result.success(CalendarWriteResult("direct", 99L, title, "2026-12-28 14:00", "2026-12-28 15:00"))
        }

        override fun updateCalendarEvent(
            eventId: Long,
            title: String?,
            startEpochMs: Long?,
            endEpochMs: Long?,
            location: String?,
            description: String?,
        ) = Result.success(CalendarWriteResult("direct", eventId, title ?: "Standup", "2026-12-28 14:00", "2026-12-28 15:00"))

        override fun deleteCalendarEvent(eventId: Long) = Result.success(true)

        override fun openCalendarInsertFallback(
            title: String,
            startEpochMs: Long,
            endEpochMs: Long,
            allDay: Boolean,
            location: String?,
            description: String?,
        ): Result<CalendarWriteResult> {
            lastCalendarMode = "intent_fallback"
            return Result.success(CalendarWriteResult("intent_fallback", null, title, "2026-12-28 14:00", "2026-12-28 15:00"))
        }

        override fun readClipboard() = Result.success(ClipboardReadResult(true, "hello", false, 5))

        override fun writeClipboard(text: String): Result<Unit> {
            lastClipboardWrite = text
            return Result.success(Unit)
        }

        override suspend fun getCoarseLocation() =
            Result.success(CoarseLocationInfo(31.2304, 121.4737, 150f, "network", "2026-12-28 10:00", 2L))

        override fun listInstalledApps(query: String?, limit: Int) = Result.success(
            listOf(
                InstalledAppInfo("WeChat", "com.tencent.mm"),
                InstalledAppInfo("Bilibili", "tv.danmaku.bili"),
            ).filter {
                query.isNullOrBlank() || it.label.contains(query, true) || it.packageName.contains(query, true)
            }.take(limit)
        )

        override fun openApp(packageName: String): Result<String> {
            lastOpenedApp = packageName
            return Result.success("Opened app $packageName.")
        }

        override fun openUri(uri: String, packageName: String?): Result<String> {
            lastOpenedUri = uri to packageName
            return Result.success("Opened URI: $uri")
        }

        override fun openMap(query: String?, latitude: Double?, longitude: Double?, label: String?) = Result.success("Opened map app.")
        override fun openDialer(phone: String): Result<String> {
            lastOpenedDial = phone
            return Result.success("Opened dialer for $phone.")
        }
        override fun openSmsDraft(phone: String, body: String?) = Result.success("Opened SMS draft.")
        override fun shareText(text: String, title: String?) = Result.success("Opened share sheet.")
        override fun openSettings(target: String) = Result.success("Opened settings: $target.")
    }

    private fun ctx(perms: Set<String>) = ConnectorExecutionContext(
        isLoggedIn = false,
        grantedPermissions = perms,
        defaultUserAgent = "TestUA",
        cookieProvider = { null },
    )

    @Test
    fun conservativeDefaultPermissionsOnlyEnableStatusAndAlarm() {
        val defaults = ConnectorConfig(id = ConnectorId.DEVICE).effectivePermissions(DevicePermissionIds.ALL)
        assertEquals(setOf(DevicePermissionIds.STATUS_READ, DevicePermissionIds.ALARM_WRITE), defaults)
    }

    @Test
    fun timeParserHandlesRelativeAndRolloverFormats() {
        val plus30m = DeviceTimeParser.parseEpochMs("+30m", zone, fixedNowMs, allowPast = false).getOrThrow()
        assertEquals(fixedNowMs + 30 * 60_000L, plus30m)

        val pastClock = DeviceTimeParser.parseEpochMs("09:15", zone, fixedNowMs, allowPast = false).getOrThrow()
        assertEquals("2026-12-29 09:15", DeviceTimeParser.formatEpochMs(pastClock, zone))

        val days = DeviceTimeParser.parseAlarmDays("mon,wed,fri").getOrThrow()
        assertEquals(listOf(2, 4, 6), days)
    }

    @Test
    fun cachePolicyIsAlwaysNullAndHelpShowsLivePermissionTags() = runTest {
        val connector = DeviceConnector(FakeDeviceDriver(), nowMs = { fixedNowMs }, zoneId = { zone })
        val defaultCtx = ctx(setOf(DevicePermissionIds.STATUS_READ, DevicePermissionIds.ALARM_WRITE))
        assertNull(connector.resolveCachePolicy(listOf("time"), defaultCtx))
        assertNull(connector.resolveCachePolicy(listOf("calendar", "events"), defaultCtx))

        val help = connector.execute(listOf("-h"), defaultCtx).output
        assertTrue(help.contains("time") && help.contains("[allowed]"))
        assertTrue(help.contains("calendar") && help.contains("[denied]"))
    }

    @Test
    fun reminderDegradesToInexactWhenExactAlarmNotGranted() = runTest {
        val driver = FakeDeviceDriver().apply {
            granted.add(DeviceOsPermission.NOTIFICATIONS)
            nextReminderExact = false
        }
        val gate = DeviceInteractionGate()
        val connector = DeviceConnector(driver, gate, nowMs = { fixedNowMs }, zoneId = { zone })

        val job = async {
            connector.execute(
                listOf("remind", "add", "--title", "Drink water", "--at", "+15m", "--json"),
                ctx(setOf(DevicePermissionIds.REMINDER_WRITE)),
            )
        }
        val prompt = gate.currentPrompt.filterNotNull().first()
        assertTrue(prompt is DevicePendingPrompt.ActionApproval)
        gate.resolve(prompt.id, true)

        val res = job.await()
        assertFalse(res.isError)
        assertTrue(res.output.contains("\"exact\":false"))
    }

    @Test
    fun calendarAddFallsBackToIntentWhenWritePermissionDenied() = runTest {
        val driver = FakeDeviceDriver()
        val gate = DeviceInteractionGate()
        val connector = DeviceConnector(driver, gate, nowMs = { fixedNowMs }, zoneId = { zone })

        val job = async {
            connector.execute(
                listOf("calendar", "add", "--title", "Sync", "--start", "2026-12-28 14:00", "--json"),
                ctx(setOf(DevicePermissionIds.CALENDAR_WRITE)),
            )
        }
        val approval = gate.currentPrompt.filterNotNull().first()
        assertTrue(approval is DevicePendingPrompt.ActionApproval)
        gate.resolve(approval.id, true)

        val permPrompt = gate.currentPrompt.filterNotNull().first { it.id != approval.id }
        assertTrue(permPrompt is DevicePendingPrompt.PermissionRequest)
        gate.resolve(permPrompt.id, false)

        val res = job.await()
        assertFalse(res.isError)
        assertEquals("intent_fallback", driver.lastCalendarMode)
        assertTrue(res.output.contains("\"mode\":\"intent_fallback\""))
    }

    @Test
    fun rejectedWriteActionReturnsPermissionDeniedWithoutSideEffects() = runTest {
        val driver = FakeDeviceDriver()
        val gate = DeviceInteractionGate()
        val connector = DeviceConnector(driver, gate, nowMs = { fixedNowMs }, zoneId = { zone })

        val job = async {
            connector.execute(
                listOf("open", "dial", "10086"),
                ctx(setOf(DevicePermissionIds.OPEN_ACTION)),
            )
        }
        val approval = gate.currentPrompt.filterNotNull().first()
        gate.resolve(approval.id, false)

        val res = job.await()
        assertTrue(res.isError)
        assertEquals(CliErrorCode.PERMISSION_DENIED, res.errorCode)
        assertNull(driver.lastOpenedDial)
    }

    @Test
    fun appsListAndOpenAppEnforcePermissionsAndApproval() = runTest {
        val driver = FakeDeviceDriver()
        val gate = DeviceInteractionGate()
        val connector = DeviceConnector(driver, gate, nowMs = { fixedNowMs }, zoneId = { zone })

        val denied = connector.execute(listOf("apps"), ctx(emptySet()))
        assertTrue(denied.isError)
        assertEquals(CliErrorCode.PERMISSION_DENIED, denied.errorCode)

        val listed = connector.execute(
            listOf("apps", "wechat", "--json"),
            ctx(setOf(DevicePermissionIds.APPS_READ)),
        )
        assertFalse(listed.isError)
        assertTrue(listed.output.contains("com.tencent.mm"))

        // Bare "list" / "ls" behaves as listing all apps rather than searching for substring "list"
        val listedAll = connector.execute(
            listOf("apps", "list", "--json"),
            ctx(setOf(DevicePermissionIds.APPS_READ)),
        )
        assertFalse(listedAll.isError)
        assertTrue(listedAll.output.contains("com.tencent.mm") && listedAll.output.contains("tv.danmaku.bili"))

        val job = async {
            connector.execute(
                listOf("open", "app", "com.tencent.mm"),
                ctx(setOf(DevicePermissionIds.OPEN_ACTION)),
            )
        }
        val approval = gate.currentPrompt.filterNotNull().first() as DevicePendingPrompt.ActionApproval
        assertTrue(approval.summary.contains("WeChat"))
        gate.resolve(approval.id, true)

        val opened = job.await()
        assertFalse(opened.isError)
        assertEquals("com.tencent.mm", driver.lastOpenedApp)
    }

    @Test
    fun openUriBlocksDangerousSchemesAndApprovesDeepLinks() = runTest {
        val driver = FakeDeviceDriver()
        val gate = DeviceInteractionGate()
        val connector = DeviceConnector(driver, gate, nowMs = { fixedNowMs }, zoneId = { zone })
        val perms = ctx(setOf(DevicePermissionIds.OPEN_ACTION))

        for (bad in listOf("file:///etc/passwd", "content://media/external/images/1", "intent://scan/#Intent;end", "javascript:alert(1)")) {
            val res = connector.execute(listOf("open", "uri", bad), perms)
            assertTrue("Expected error for $bad", res.isError)
            assertEquals(CliErrorCode.INVALID_ARGS, res.errorCode)
        }

        val job = async {
            connector.execute(
                listOf("open", "uri", "bilibili://video/BV1Y32Ez6ETc", "--package", "tv.danmaku.bili"),
                perms,
            )
        }
        val approval = gate.currentPrompt.filterNotNull().first() as DevicePendingPrompt.ActionApproval
        assertTrue(approval.details.any { it.second == "bilibili://video/BV1Y32Ez6ETc" })
        gate.resolve(approval.id, true)

        val res = job.await()
        assertFalse(res.isError)
        assertEquals("bilibili://video/BV1Y32Ez6ETc" to "tv.danmaku.bili", driver.lastOpenedUri)
    }

    @Test
    fun destructiveAndOpenScopesSupportDefaultAllowAndSaveAlwaysAllow() = runTest {
        val approvedScopes = mutableSetOf<String>()
        val driver = FakeDeviceDriver()
        val gate = DeviceInteractionGate(
            isScopeAutoApproved = { it in approvedScopes },
            onScopeAutoApproved = { approvedScopes.add(it) },
        )
        val connector = DeviceConnector(driver, gate, nowMs = { fixedNowMs }, zoneId = { zone })
        val perms = ctx(setOf(DevicePermissionIds.REMINDER_WRITE, DevicePermissionIds.OPEN_ACTION))

        val r1 = driver.scheduleReminder("One", "", fixedNowMs + 60_000L, ReminderRepeat.NONE).getOrThrow()
        val r2 = driver.scheduleReminder("Two", "", fixedNowMs + 120_000L, ReminderRepeat.DAILY).getOrThrow()

        // First cancel shows prompt with approvalScope and high-risk flag.
        val cancel1 = async { connector.execute(listOf("remind", "cancel", r1.id), perms) }
        val prompt = gate.currentPrompt.filterNotNull().first() as DevicePendingPrompt.ActionApproval
        assertTrue(prompt.isDestructive)
        assertEquals(DeviceApprovalScopes.REMIND_CANCEL, prompt.approvalScope)
        assertTrue(DeviceApprovalScopes.find(prompt.approvalScope)?.isHighRisk == true)
        gate.resolve(prompt.id, accepted = true, alwaysAllow = true)
        assertFalse(cancel1.await().isError)
        assertTrue(DeviceApprovalScopes.REMIND_CANCEL in approvedScopes)

        // Second cancel auto-approves without prompting.
        val cancel2 = connector.execute(listOf("remind", "cancel", r2.id), perms)
        assertFalse(cancel2.isError)
        assertTrue(driver.listReminders().isEmpty())

        // Pre-authorized open.app skips dialog too.
        approvedScopes.add(DeviceApprovalScopes.OPEN_APP)
        val opened = connector.execute(listOf("open", "app", "com.tencent.mm"), perms)
        assertFalse(opened.isError)
        assertEquals("com.tencent.mm", driver.lastOpenedApp)
    }

    @Test
    fun deviceApprovalScopeCatalogHasUniqueIds() {
        val ids = DeviceApprovalScopes.ALL.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(DeviceApprovalScopes.find(DeviceApprovalScopes.REMIND_CANCEL)?.isHighRisk == true)
        assertTrue(DeviceApprovalScopes.find(DeviceApprovalScopes.CALENDAR_DELETE)?.isHighRisk == true)
        assertTrue(DeviceApprovalScopes.find(DeviceApprovalScopes.OPEN_URI)?.isHighRisk == true)
    }

    @Test
    fun quickPromptIsSingleConciseEnglishSentence() {
        val connector = DeviceConnector(FakeDeviceDriver(), nowMs = { fixedNowMs }, zoneId = { zone })
        val prompt = connector.quickPrompt(ctx(emptySet()))
        assertFalse(prompt.contains('\n'))
        assertFalse(prompt.contains("run_js"))
        assertFalse(prompt.contains("--json"))
    }
}
