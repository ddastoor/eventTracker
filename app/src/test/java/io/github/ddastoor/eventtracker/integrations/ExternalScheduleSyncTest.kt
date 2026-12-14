package io.github.ddastoor.eventtracker.integrations

import io.github.ddastoor.eventtracker.data.ApiException
import io.github.ddastoor.eventtracker.data.AuthRequiredException
import io.github.ddastoor.eventtracker.data.Event
import io.github.ddastoor.eventtracker.data.GoogleTasksApi
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

class ExternalScheduleSyncTest {
    private val server = MockWebServer().apply { start() }
    private val baseUrl = server.url("/tasks/v1").toString().trimEnd('/')
    private val utc = ZoneId.of("UTC")
    private val ist = ZoneId.of("Asia/Kolkata")

    @After
    fun tearDown() = server.shutdown()

    // ---------------------------------------------------------------- ExternalScheduleReconciler

    @Test
    fun `reconcileCalendarStart updates when postponed by 2 days`() {
        val original = LocalDateTime.of(2026, 12, 18, 11, 30, 0).atZone(utc).toEpochSecond()
        val postponed = LocalDateTime.of(2026, 12, 20, 14, 0, 0).atZone(utc).toEpochSecond()
        val event = Event("e1", original, "dentist", calendarEventId = 42L)

        val result = ExternalScheduleReconciler.reconcileCalendarStart(
            event = event,
            calendarStartMillis = postponed * 1000L,
            isDeleted = false,
        )
        assertEquals(postponed, result)
    }

    @Test
    fun `reconcileCalendarStart returns null within 60 second threshold or when deleted or missing`() {
        val original = 1_800_000_000L
        val event = Event("e1", original, "dentist", calendarEventId = 42L)

        assertNull(ExternalScheduleReconciler.reconcileCalendarStart(event, (original + 30L) * 1000L, isDeleted = false))
        assertNull(ExternalScheduleReconciler.reconcileCalendarStart(event, (original - 59L) * 1000L, isDeleted = false))
        assertNull(ExternalScheduleReconciler.reconcileCalendarStart(event, (original + 86_400L) * 1000L, isDeleted = true))
        assertNull(ExternalScheduleReconciler.reconcileCalendarStart(event, null, isDeleted = false))
    }

    @Test
    fun `reconcileTaskDue postpones date while preserving exact local time of day`() {
        val original = LocalDateTime.of(2026, 12, 18, 11, 30, 0).atZone(ist).toEpochSecond()
        val event = Event("e2", original, "dentist", googleTaskId = "task_123")

        val reconciled = ExternalScheduleReconciler.reconcileTaskDue(
            event = event,
            dueIso = "2026-12-22T00:00:00.000Z",
            status = "needsAction",
            zone = ist,
        )
        assertNotNull(reconciled)
        val local = Instant.ofEpochSecond(reconciled!!).atZone(ist).toLocalDateTime()
        assertEquals(2026, local.year)
        assertEquals(12, local.monthValue)
        assertEquals(22, local.dayOfMonth)
        assertEquals(11, local.hour)
        assertEquals(30, local.minute)
        assertEquals(0, local.second)
    }

    @Test
    fun `reconcileTaskDue returns null for same date, completed task, or blank due`() {
        val original = LocalDateTime.of(2026, 12, 18, 11, 30, 0).atZone(ist).toEpochSecond()
        val event = Event("e2", original, "dentist", googleTaskId = "task_123")

        assertNull(ExternalScheduleReconciler.reconcileTaskDue(event, "2026-12-18T00:00:00.000Z", "needsAction", ist))
        assertNull(ExternalScheduleReconciler.reconcileTaskDue(event, "2026-12-22T00:00:00.000Z", "completed", ist))
        assertNull(ExternalScheduleReconciler.reconcileTaskDue(event, "", "needsAction", ist))
        assertNull(ExternalScheduleReconciler.reconcileTaskDue(event, null, "needsAction", ist))
    }

    @Test
    fun `formatTaskDueIso formats local date as RFC 3339 midnight UTC`() {
        val epoch = LocalDateTime.of(2026, 12, 18, 11, 30, 0).atZone(ist).toEpochSecond()
        assertEquals("2026-12-18T00:00:00.000Z", ExternalScheduleReconciler.formatTaskDueIso(epoch, ist))
    }

    @Test
    fun `formatTaskTitleWithTime includes exact local time in title`() {
        val epoch = LocalDateTime.of(2026, 12, 18, 16, 30, 0).atZone(ist).toEpochSecond()
        assertEquals("Dentist (4:30 PM)", ExternalScheduleReconciler.formatTaskTitleWithTime("Dentist", epoch, ist))

        val morningEpoch = LocalDateTime.of(2026, 12, 18, 9, 5, 0).atZone(utc).toEpochSecond()
        assertEquals("Oil change (9:05 AM)", ExternalScheduleReconciler.formatTaskTitleWithTime(" Oil change ", morningEpoch, utc))
    }

    @Test
    fun `formatTaskNotesWithSchedule handles note, blank note, and idempotency without duplicating prefix`() {
        val epoch = LocalDateTime.of(2026, 12, 18, 16, 30, 0).atZone(ist).toEpochSecond()
        val expectedHeader = "Scheduled: Fri, Dec 18, 2026 · 4:30 PM"

        // With user note
        val withNote = ExternalScheduleReconciler.formatTaskNotesWithSchedule("  Dr. Patel — Room 4  ", epoch, ist)
        assertEquals("$expectedHeader\nDr. Patel — Room 4", withNote)

        // Blank note
        val blankNote = ExternalScheduleReconciler.formatTaskNotesWithSchedule("   ", epoch, ist)
        assertEquals(expectedHeader, blankNote)

        // Idempotent when called again with already-prefixed note
        val secondPass = ExternalScheduleReconciler.formatTaskNotesWithSchedule(withNote, epoch, ist)
        assertEquals(withNote, secondPass)
        assertEquals(1, secondPass.split("Scheduled:").size - 1)

        // Replaces old Scheduled header cleanly when rescheduled to a new date/time
        val rescheduledEpoch = LocalDateTime.of(2026, 12, 19, 17, 30, 0).atZone(ist).toEpochSecond()
        val rescheduledNotes = ExternalScheduleReconciler.formatTaskNotesWithSchedule(withNote, rescheduledEpoch, ist)
        assertEquals("Scheduled: Sat, Dec 19, 2026 · 5:30 PM\nDr. Patel — Room 4", rescheduledNotes)
        assertEquals(1, rescheduledNotes.split("Scheduled:").size - 1)

        // Idempotent on blank-note scheduled header too
        assertEquals(
            "Scheduled: Sat, Dec 19, 2026 · 5:30 PM",
            ExternalScheduleReconciler.formatTaskNotesWithSchedule(blankNote, rescheduledEpoch, ist),
        )
    }

    // ---------------------------------------------------------------- GoogleTasksApi

    @Test
    fun `GoogleTasksApi createTask, updateTask, getTask, and deleteTask`(): Unit = runBlocking {
        val api = GoogleTasksApi(tokenProvider = { "tasks-token" }, baseUrl = baseUrl)

        server.enqueue(
            MockResponse().setBody(
                """{"id":"task_abc","title":"Dentist","notes":"Dr. Patel","due":"2026-12-18T00:00:00.000Z","status":"needsAction","webViewLink":"https://tasks.google.com/task/task_abc"}""",
            ),
        )
        val created = api.createTask("Dentist", "Dr. Patel", "2026-12-18T00:00:00.000Z")
        assertEquals("task_abc", created.id)
        assertEquals("Dentist", created.title)
        assertEquals("2026-12-18T00:00:00.000Z", created.due)
        assertEquals("https://tasks.google.com/task/task_abc", created.webViewLink)
        val createReq = server.takeRequest()
        assertEquals("POST", createReq.method)
        assertEquals("/tasks/v1/lists/@default/tasks", createReq.requestUrl!!.encodedPath)
        assertEquals("Bearer tasks-token", createReq.getHeader("Authorization"))
        assertTrue(createReq.body.readUtf8().contains(""""due":"2026-12-18T00:00:00.000Z""""))

        server.enqueue(
            MockResponse().setBody(
                """{"id":"task_abc","title":"Dentist","notes":"Postponed","due":"2026-12-22T00:00:00.000Z","status":"needsAction","webViewLink":"https://tasks.google.com/task/task_abc"}""",
            ),
        )
        val updated = api.updateTask("task_abc", "Dentist", "Postponed", "2026-12-22T00:00:00.000Z")
        assertEquals("2026-12-22T00:00:00.000Z", updated.due)
        assertEquals("https://tasks.google.com/task/task_abc", updated.webViewLink)
        val updateReq = server.takeRequest()
        assertEquals("PATCH", updateReq.method)
        assertEquals("/tasks/v1/lists/@default/tasks/task_abc", updateReq.requestUrl!!.encodedPath)

        server.enqueue(
            MockResponse().setBody(
                """{"id":"task_abc","title":"Dentist","due":"2026-12-22T00:00:00.000Z","status":"needsAction","webViewLink":"https://tasks.google.com/task/task_abc"}""",
            ),
        )
        val fetched = api.getTask("task_abc")
        assertNotNull(fetched)
        assertEquals("2026-12-22T00:00:00.000Z", fetched!!.due)
        assertEquals("https://tasks.google.com/task/task_abc", fetched.webViewLink)
        val getReq = server.takeRequest()
        assertEquals("GET", getReq.method)
        assertEquals("/tasks/v1/lists/@default/tasks/task_abc", getReq.requestUrl!!.encodedPath)

        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"code":404,"message":"Not found"}}"""))
        assertNull(api.getTask("missing_task"))
        server.takeRequest()

        server.enqueue(MockResponse().setResponseCode(204))
        api.deleteTask("task_abc")
        val deleteReq = server.takeRequest()
        assertEquals("DELETE", deleteReq.method)
        assertEquals("/tasks/v1/lists/@default/tasks/task_abc", deleteReq.requestUrl!!.encodedPath)

        // 404 on delete is ignored cleanly
        server.enqueue(MockResponse().setResponseCode(404))
        api.deleteTask("already_gone")
        server.takeRequest()
    }

    @Test
    fun `GoogleTasksApi refreshes token once on 401 and retries`(): Unit = runBlocking {
        val calls = mutableListOf<Boolean>()
        val api = GoogleTasksApi(
            tokenProvider = { force ->
                calls += force
                if (force) "fresh-token" else "stale-token"
            },
            baseUrl = baseUrl,
        )
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"Invalid Credentials"}}"""))
        server.enqueue(MockResponse().setBody("""{"id":"t1","title":"Dentist","due":"2026-12-20T00:00:00.000Z"}"""))

        val task = api.getTask("t1")
        assertEquals("t1", task?.id)
        assertEquals(listOf(false, true), calls)
        assertEquals("Bearer stale-token", server.takeRequest().getHeader("Authorization"))
        assertEquals("Bearer fresh-token", server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun `GoogleTasksApi surfaces helpful errors on 403 insufficient scope and API disabled`(): Unit = runBlocking {
        val api = GoogleTasksApi(tokenProvider = { "tok" }, baseUrl = baseUrl)

        server.enqueue(
            MockResponse().setResponseCode(403).setBody(
                """{"error":{"code":403,"message":"Request had insufficient authentication scopes.","details":[{"reason":"ACCESS_TOKEN_SCOPE_INSUFFICIENT"}]}}""",
            ),
        )
        val scopeErr = runCatching { api.getTask("t1") }.exceptionOrNull()
        assertTrue("Expected AuthRequiredException on insufficient scope", scopeErr is AuthRequiredException)

        server.enqueue(
            MockResponse().setResponseCode(403).setBody(
                """{"error":{"code":403,"message":"Google Tasks API has not been used in project 123 before or it is disabled."}}""",
            ),
        )
        val disabledErr = runCatching { api.getTask("t1") }.exceptionOrNull() as ApiException
        assertEquals(403, disabledErr.code)
        assertTrue(
            "Expected helpful Google Tasks API enablement hint",
            disabledErr.message!!.contains("Google Tasks API", ignoreCase = true) &&
                disabledErr.message!!.contains("enable", ignoreCase = true),
        )
    }
}

class FutureAlertTestApp : io.github.ddastoor.eventtracker.EventTrackerApp() {
    override fun createContainer(): io.github.ddastoor.eventtracker.AppContainer =
        io.github.ddastoor.eventtracker.AppContainer(this, connectToGoogle = false)
}

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35], application = FutureAlertTestApp::class)
class FutureEventAlertReceiverTest {

    private fun awaitCondition(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(25)
        }
        assertTrue("Timed out waiting for condition", predicate())
    }

    @Test
    fun `ACTION_POSTPONE_FUTURE_EVENT shifts event timestamp by 1h and 1d in Repository`() {
        val app = org.robolectric.RuntimeEnvironment.getApplication() as FutureAlertTestApp
        val repo = app.container.repository
        val baseTs = io.github.ddastoor.eventtracker.data.nowEpochSeconds() + 600L
        val dentist = io.github.ddastoor.eventtracker.data.EventType("dentist", "Dentist", 0xFF7B4FC9, "🦷", true, 100)
        val event = Event(id = "e_alert_1", timestamp = baseTs, typeId = "dentist", note = "Checkup")

        repo.submit(io.github.ddastoor.eventtracker.data.Op.UpsertType(dentist))
        repo.submit(io.github.ddastoor.eventtracker.data.Op.UpsertEvent(event))
        awaitCondition { repo.snapshot.value.events.any { it.id == "e_alert_1" } }

        val receiver = io.github.ddastoor.eventtracker.reminders.FutureEventAlertReceiver()

        // 1. Snooze 1h (+3600L)
        receiver.onReceive(
            app,
            android.content.Intent(io.github.ddastoor.eventtracker.reminders.FutureEventAlertReceiver.ACTION_POSTPONE_FUTURE_EVENT).apply {
                putExtra(io.github.ddastoor.eventtracker.reminders.FutureEventAlertReceiver.EXTRA_EVENT_ID, "e_alert_1")
                putExtra(io.github.ddastoor.eventtracker.reminders.FutureEventAlertReceiver.EXTRA_DELAY_SECONDS, 3_600L)
                putExtra(io.github.ddastoor.eventtracker.reminders.FutureEventAlertReceiver.EXTRA_NOTIFICATION_ID, 70_001)
            },
        )
        awaitCondition {
            repo.snapshot.value.events.firstOrNull { it.id == "e_alert_1" }?.timestamp == baseTs + 3_600L
        }
        assertEquals(baseTs + 3_600L, repo.snapshot.value.events.single { it.id == "e_alert_1" }.timestamp)

        // 2. Postpone 1d (+86400L)
        receiver.onReceive(
            app,
            android.content.Intent(io.github.ddastoor.eventtracker.reminders.FutureEventAlertReceiver.ACTION_POSTPONE_FUTURE_EVENT).apply {
                putExtra(io.github.ddastoor.eventtracker.reminders.FutureEventAlertReceiver.EXTRA_EVENT_ID, "e_alert_1")
                putExtra(io.github.ddastoor.eventtracker.reminders.FutureEventAlertReceiver.EXTRA_DELAY_SECONDS, 86_400L)
                putExtra(io.github.ddastoor.eventtracker.reminders.FutureEventAlertReceiver.EXTRA_NOTIFICATION_ID, 70_001)
            },
        )
        awaitCondition {
            repo.snapshot.value.events.firstOrNull { it.id == "e_alert_1" }?.timestamp == baseTs + 3_600L + 86_400L
        }
        assertEquals(
            baseTs + 3_600L + 86_400L,
            repo.snapshot.value.events.single { it.id == "e_alert_1" }.timestamp,
        )
    }

    @Test
    fun `FutureEventAlertReceiver posts high-priority alert and BootCompletedReceiver reschedules`() {
        val app = org.robolectric.RuntimeEnvironment.getApplication() as FutureAlertTestApp
        org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val repo = app.container.repository
        val now = io.github.ddastoor.eventtracker.data.nowEpochSeconds()
        val dentist = io.github.ddastoor.eventtracker.data.EventType("dentist", "Dentist", 0xFF7B4FC9, "🦷", true, 100)
        val dueNow = Event(id = "e_due_now", timestamp = now, typeId = "dentist", note = "Dr. Patel")
        val futureEvent = Event(id = "e_future_boot", timestamp = now + 7_200L, typeId = "dentist", note = "Follow-up")

        repo.submit(io.github.ddastoor.eventtracker.data.Op.UpsertType(dentist))
        repo.submit(io.github.ddastoor.eventtracker.data.Op.UpsertEvent(dueNow))
        repo.submit(io.github.ddastoor.eventtracker.data.Op.UpsertEvent(futureEvent))
        awaitCondition { repo.snapshot.value.events.size == 2 }

        io.github.ddastoor.eventtracker.reminders.FutureEventAlertReceiver().onReceive(
            app,
            android.content.Intent(io.github.ddastoor.eventtracker.reminders.FutureEventAlertReceiver.ACTION_FUTURE_EVENT_ALERT).apply {
                putExtra(io.github.ddastoor.eventtracker.reminders.FutureEventAlertReceiver.EXTRA_EVENT_ID, "e_due_now")
            },
        )
        val nm = app.getSystemService(android.app.NotificationManager::class.java)
        val posted = org.robolectric.Shadows.shadowOf(nm).allNotifications
        assertTrue(
            "Expected upcoming event alert notification on CHANNEL_UPCOMING",
            posted.any { it.channelId == io.github.ddastoor.eventtracker.reminders.ReminderNotifications.CHANNEL_UPCOMING },
        )

        io.github.ddastoor.eventtracker.reminders.BootCompletedReceiver().onReceive(
            app,
            android.content.Intent(android.content.Intent.ACTION_BOOT_COMPLETED),
        )
        val am = app.getSystemService(android.app.AlarmManager::class.java)
        val scheduled = org.robolectric.Shadows.shadowOf(am).scheduledAlarms
        assertTrue(
            "Expected future event alarm scheduled after BOOT_COMPLETED",
            scheduled.any { it.triggerAtMs == (now + 7_200L) * 1000L },
        )
    }

    @Test
    fun `BootCompletedReceiver upgrades alarms on ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED`() {
        val app = org.robolectric.RuntimeEnvironment.getApplication() as FutureAlertTestApp
        val repo = app.container.repository
        val now = io.github.ddastoor.eventtracker.data.nowEpochSeconds()
        val dentist = io.github.ddastoor.eventtracker.data.EventType("dentist", "Dentist", 0xFF7B4FC9, "🦷", true, 100)
        val futureEvent = Event(id = "e_exact_perm", timestamp = now + 5_400L, typeId = "dentist", note = "Exact alarm test")

        org.robolectric.shadows.ShadowAlarmManager.setCanScheduleExactAlarms(false)
        org.junit.Assert.assertFalse(io.github.ddastoor.eventtracker.reminders.FutureEventAlertScheduler.canScheduleExact(app))

        repo.submit(io.github.ddastoor.eventtracker.data.Op.UpsertType(dentist))
        repo.submit(io.github.ddastoor.eventtracker.data.Op.UpsertEvent(futureEvent))
        awaitCondition { repo.snapshot.value.events.any { it.id == "e_exact_perm" } }

        val am = app.getSystemService(android.app.AlarmManager::class.java)
        io.github.ddastoor.eventtracker.reminders.FutureEventAlertScheduler.cancelAll(app)

        org.robolectric.shadows.ShadowAlarmManager.setCanScheduleExactAlarms(true)
        assertTrue(io.github.ddastoor.eventtracker.reminders.FutureEventAlertScheduler.canScheduleExact(app))

        io.github.ddastoor.eventtracker.reminders.BootCompletedReceiver().onReceive(
            app,
            android.content.Intent(android.app.AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED),
        )

        val scheduled = org.robolectric.Shadows.shadowOf(am).scheduledAlarms
        assertTrue(
            "Expected future event alarm rescheduled on SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED",
            scheduled.any { it.triggerAtMs == (now + 5_400L) * 1000L },
        )
    }

    @Test
    fun `GoogleTasksApi openGoogleTasksApp launches deep link in Tasks package or falls back to web`() {
        val app = org.robolectric.RuntimeEnvironment.getApplication() as FutureAlertTestApp
        val shadowApp = org.robolectric.Shadows.shadowOf(app)
        while (shadowApp.nextStartedActivity != null) { /* drain prior intents */ }

        assertTrue(GoogleTasksApi.openGoogleTasksApp(app, "https://tasks.google.com/task/task_42"))
        val deepIntent = shadowApp.nextStartedActivity
        assertNotNull(deepIntent)
        assertEquals(android.content.Intent.ACTION_VIEW, deepIntent!!.action)
        assertEquals("https://tasks.google.com/task/task_42", deepIntent.dataString)
        assertEquals(GoogleTasksApi.GOOGLE_TASKS_PACKAGE, deepIntent.`package`)

        assertTrue(GoogleTasksApi.openGoogleTasksApp(app, null))
        val fallbackIntent = shadowApp.nextStartedActivity
        assertNotNull(fallbackIntent)
        assertEquals(android.content.Intent.ACTION_VIEW, fallbackIntent!!.action)
        assertEquals(GoogleTasksApi.DEFAULT_WEB_URL, fallbackIntent.dataString)
    }

    @Test
    fun `CalendarSyncManager upsertCalendarEvent sets HAS_ALARM and exact 0-min METHOD_ALERT reminder on insert and update`() {
        val app = org.robolectric.RuntimeEnvironment.getApplication() as FutureAlertTestApp
        org.robolectric.Shadows.shadowOf(app).grantPermissions(
            android.Manifest.permission.READ_CALENDAR,
            android.Manifest.permission.WRITE_CALENDAR,
        )

        val insertedEvents = mutableListOf<android.content.ContentValues>()
        val updatedEvents = mutableListOf<android.content.ContentValues>()
        val insertedReminders = mutableListOf<android.content.ContentValues>()
        var reminderDeletes = 0

        val fakeCalendarProvider = object : android.content.ContentProvider() {
            override fun onCreate(): Boolean = true

            override fun query(
                uri: android.net.Uri,
                projection: Array<out String>?,
                selection: String?,
                selectionArgs: Array<out String>?,
                sortOrder: String?,
            ): android.database.Cursor? {
                if (uri == android.provider.CalendarContract.Calendars.CONTENT_URI) {
                    return android.database.MatrixCursor(
                        arrayOf(
                            android.provider.CalendarContract.Calendars._ID,
                            android.provider.CalendarContract.Calendars.ACCOUNT_NAME,
                            android.provider.CalendarContract.Calendars.IS_PRIMARY,
                        ),
                    ).apply {
                        addRow(arrayOf<Any>(10L, "me@gmail.com", 1))
                    }
                }
                return null
            }

            override fun getType(uri: android.net.Uri): String? = null

            override fun insert(uri: android.net.Uri, values: android.content.ContentValues?): android.net.Uri? {
                val copy = android.content.ContentValues(values)
                return when (uri) {
                    android.provider.CalendarContract.Events.CONTENT_URI -> {
                        insertedEvents += copy
                        android.content.ContentUris.withAppendedId(uri, 555L)
                    }
                    android.provider.CalendarContract.Reminders.CONTENT_URI -> {
                        insertedReminders += copy
                        android.content.ContentUris.withAppendedId(uri, insertedReminders.size.toLong())
                    }
                    else -> null
                }
            }

            override fun delete(uri: android.net.Uri, selection: String?, selectionArgs: Array<out String>?): Int {
                if (uri == android.provider.CalendarContract.Reminders.CONTENT_URI) {
                    reminderDeletes++
                    return 1
                }
                return 0
            }

            override fun update(
                uri: android.net.Uri,
                values: android.content.ContentValues?,
                selection: String?,
                selectionArgs: Array<out String>?,
            ): Int {
                if (uri.toString().startsWith(android.provider.CalendarContract.Events.CONTENT_URI.toString())) {
                    updatedEvents += android.content.ContentValues(values)
                    return 1
                }
                return 0
            }
        }
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(
            android.provider.CalendarContract.AUTHORITY,
            fakeCalendarProvider,
        )

        val type = io.github.ddastoor.eventtracker.data.EventType("dentist", "Dentist", 0xFF7B4FC9, "🦷", true, 100)
        val ts = io.github.ddastoor.eventtracker.data.nowEpochSeconds() + 3_600L

        // 1. Insert new calendar event
        val insertedId = CalendarSyncManager.upsertCalendarEvent(
            context = app,
            accountEmail = "me@gmail.com",
            type = type,
            event = Event("e_cal_1", ts, "dentist", note = "Cleaning"),
        )
        assertEquals(555L, insertedId)
        assertEquals(1, insertedEvents.size)
        assertEquals(1, insertedEvents.single().getAsInteger(android.provider.CalendarContract.Events.HAS_ALARM))
        assertEquals(1, reminderDeletes)
        assertEquals(1, insertedReminders.size)
        assertEquals(555L, insertedReminders[0].getAsLong(android.provider.CalendarContract.Reminders.EVENT_ID))
        assertEquals(0, insertedReminders[0].getAsInteger(android.provider.CalendarContract.Reminders.MINUTES))
        assertEquals(
            android.provider.CalendarContract.Reminders.METHOD_ALERT,
            insertedReminders[0].getAsInteger(android.provider.CalendarContract.Reminders.METHOD),
        )

        // 2. Update existing calendar event
        val updatedId = CalendarSyncManager.upsertCalendarEvent(
            context = app,
            accountEmail = "me@gmail.com",
            type = type,
            event = Event("e_cal_1", ts + 3_600L, "dentist", note = "Rescheduled", calendarEventId = 555L),
        )
        assertEquals(555L, updatedId)
        assertEquals(1, updatedEvents.size)
        assertEquals(1, updatedEvents.single().getAsInteger(android.provider.CalendarContract.Events.HAS_ALARM))
        assertEquals(2, reminderDeletes)
        assertEquals(2, insertedReminders.size)
        assertEquals(555L, insertedReminders[1].getAsLong(android.provider.CalendarContract.Reminders.EVENT_ID))
        assertEquals(0, insertedReminders[1].getAsInteger(android.provider.CalendarContract.Reminders.MINUTES))
        assertEquals(
            android.provider.CalendarContract.Reminders.METHOD_ALERT,
            insertedReminders[1].getAsInteger(android.provider.CalendarContract.Reminders.METHOD),
        )
    }
}
