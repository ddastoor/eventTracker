package io.github.ddastoor.eventtracker.integrations

import io.github.ddastoor.eventtracker.data.ApiException
import io.github.ddastoor.eventtracker.data.AuthRequiredException
import io.github.ddastoor.eventtracker.data.Event
import io.github.ddastoor.eventtracker.data.GoogleTasksApi
import io.github.ddastoor.eventtracker.data.RemoteTask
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

    @Test
    fun `selectBestMatchingCalendarEvent matches title case-insensitively, picks closest time, tie-breaks by highest id, and filters deleted, excluded, and out-of-window rows`() {
        val expected = LocalDateTime.of(2026, 12, 18, 14, 0, 0).atZone(utc).toEpochSecond()
        val exactMs = expected * 1000L

        val candidates = listOf(
            // Deleted row at exact time must be ignored
            CalendarCandidate(calendarEventId = 999L, title = "Dentist", startMillis = exactMs, isDeleted = true),
            // Already-linked id at exact time must be excluded
            CalendarCandidate(calendarEventId = 100L, title = "Dentist", startMillis = exactMs),
            // Different title must be ignored
            CalendarCandidate(calendarEventId = 101L, title = "Haircut", startMillis = exactMs),
            // Outside ±24h window (+24h + 1s) must be ignored
            CalendarCandidate(calendarEventId = 102L, title = "Dentist", startMillis = (expected + 24L * 3600L + 1L) * 1000L),
            // Valid match +2h away
            CalendarCandidate(calendarEventId = 200L, title = "  dentist  ", startMillis = (expected + 7_200L) * 1000L),
            // Closer valid match -30m away (older id)
            CalendarCandidate(calendarEventId = 201L, title = "DENTIST", startMillis = (expected - 1_800L) * 1000L),
            // Equally close valid match +30m away (higher id -> wins tie-break!)
            CalendarCandidate(calendarEventId = 205L, title = "dentist", startMillis = (expected + 1_800L) * 1000L),
        )

        val winner = ExternalScheduleReconciler.selectBestMatchingCalendarEvent(
            typeName = "Dentist",
            expectedTimestampSeconds = expected,
            candidates = candidates,
            excludedIds = setOf(100L),
        )
        assertNotNull(winner)
        assertEquals(205L, winner!!.calendarEventId)

        // Exact 24h boundary is still eligible when no closer candidate exists
        val boundaryCandidate = CalendarCandidate(
            calendarEventId = 300L,
            title = "Dentist",
            startMillis = (expected + 24L * 3600L) * 1000L,
        )
        assertEquals(
            300L,
            ExternalScheduleReconciler.selectBestMatchingCalendarEvent(
                typeName = "Dentist",
                expectedTimestampSeconds = expected,
                candidates = listOf(boundaryCandidate),
            )?.calendarEventId,
        )

        // Beyond 24h boundary returns null
        val tooFarCandidate = CalendarCandidate(
            calendarEventId = 301L,
            title = "Dentist",
            startMillis = (expected + 24L * 3600L + 1L) * 1000L,
        )
        assertNull(
            ExternalScheduleReconciler.selectBestMatchingCalendarEvent(
                typeName = "Dentist",
                expectedTimestampSeconds = expected,
                candidates = listOf(tooFarCandidate),
            ),
        )

        // Blank type name returns null
        assertNull(
            ExternalScheduleReconciler.selectBestMatchingCalendarEvent(
                typeName = "   ",
                expectedTimestampSeconds = expected,
                candidates = candidates,
            ),
        )
    }

    @Test
    fun `selectBestMatchingCalendarEvent prefers freshly created rows over minEventId, prefers Google calendars, and ignores recurring rows`() {
        val expected = LocalDateTime.of(2026, 12, 18, 14, 0, 0).atZone(utc).toEpochSecond()
        val exactMs = expected * 1000L

        val candidates = listOf(
            // Recurring event at exact time with highest ID must be ignored
            CalendarCandidate(
                calendarEventId = 900L,
                title = "Dentist",
                startMillis = exactMs,
                accountType = CalendarSyncManager.GOOGLE_ACCOUNT_TYPE,
                isRecurring = true,
            ),
            // Pre-existing Google event at exact time (id <= minEventId)
            CalendarCandidate(
                calendarEventId = 500L,
                title = "Dentist",
                startMillis = exactMs,
                accountType = CalendarSyncManager.GOOGLE_ACCOUNT_TYPE,
            ),
            // Freshly created LOCAL calendar event at exact time (id > minEventId)
            CalendarCandidate(
                calendarEventId = 502L,
                title = "Dentist",
                startMillis = exactMs,
                accountType = "LOCAL",
            ),
            // Freshly created GOOGLE calendar event shifted +5m (id > minEventId, com.google -> wins!)
            CalendarCandidate(
                calendarEventId = 501L,
                title = "Dentist",
                startMillis = (expected + 300L) * 1000L,
                accountType = CalendarSyncManager.GOOGLE_ACCOUNT_TYPE,
            ),
        )

        val winner = ExternalScheduleReconciler.selectBestMatchingCalendarEvent(
            typeName = "Dentist",
            expectedTimestampSeconds = expected,
            candidates = candidates,
            minEventId = 500L,
        )
        assertNotNull(winner)
        assertEquals(501L, winner!!.calendarEventId)

        // Without minEventId, Google account still beats local account even if local is slightly closer
        val googleOverLocal = ExternalScheduleReconciler.selectBestMatchingCalendarEvent(
            typeName = "Dentist",
            expectedTimestampSeconds = expected,
            candidates = listOf(
                CalendarCandidate(
                    calendarEventId = 600L,
                    title = "Dentist",
                    startMillis = exactMs,
                    accountType = "LOCAL",
                ),
                CalendarCandidate(
                    calendarEventId = 599L,
                    title = "Dentist",
                    startMillis = (expected + 120L) * 1000L,
                    accountType = CalendarSyncManager.GOOGLE_ACCOUNT_TYPE,
                ),
            ),
        )
        assertEquals(599L, googleOverLocal?.calendarEventId)
    }

    @Test
    fun `selectBestMatchingTask matches exact and timed-prefix titles, skips invalid candidates, prefers exact date over +-1d, and tie-breaks exact title over prefix`() {
        val expected = LocalDateTime.of(2026, 12, 18, 16, 30, 0).atZone(ist).toEpochSecond()

        val candidates = listOf(
            // Deleted task on exact date -> skip
            RemoteTask(id = "t_del", title = "Dentist", due = "2026-12-18T00:00:00.000Z", status = "needsAction", deleted = true),
            // Completed task on exact date -> skip
            RemoteTask(id = "t_done", title = "Dentist", due = "2026-12-18T00:00:00.000Z", status = "completed"),
            // Blank id -> skip
            RemoteTask(id = "   ", title = "Dentist", due = "2026-12-18T00:00:00.000Z", status = "needsAction"),
            // Already-linked excluded id -> skip
            RemoteTask(id = "t_excluded", title = "Dentist", due = "2026-12-18T00:00:00.000Z", status = "needsAction"),
            // Unrelated title or non-paren suffix -> skip
            RemoteTask(id = "t_other", title = "Dentist checkup", due = "2026-12-18T00:00:00.000Z", status = "needsAction"),
            // Missing or unparseable due date -> skip
            RemoteTask(id = "t_nodue", title = "Dentist", due = null, status = "needsAction"),
            RemoteTask(id = "t_baddue", title = "Dentist", due = "not-a-date", status = "needsAction"),
            // Too far (+2 days) -> skip
            RemoteTask(id = "t_far", title = "Dentist", due = "2026-12-20T00:00:00.000Z", status = "needsAction"),
            // Exact title but +1 day away
            RemoteTask(id = "t_plus1_exact", title = "Dentist", due = "2026-12-19T00:00:00.000Z", status = "needsAction"),
            // Timed prefix title on exact date -> beats +1d exact title!
            RemoteTask(id = "t_day0_prefix", title = "  dentist (4:30 PM)  ", due = "2026-12-18T00:00:00.000Z", status = "needsAction"),
        )

        val exactDatePrefixWinner = ExternalScheduleReconciler.selectBestMatchingTask(
            typeName = "Dentist",
            expectedTimestampSeconds = expected,
            candidates = candidates,
            excludedIds = setOf("t_excluded"),
            zone = ist,
        )
        assertEquals("t_day0_prefix", exactDatePrefixWinner?.id)

        // When exact date has both exact title and prefix title, exact title wins tie-break
        val withExactTitleDay0 = candidates + RemoteTask(
            id = "t_day0_exact",
            title = "  DENTIST  ",
            due = "2026-12-18T00:00:00.000Z",
            status = "needsAction",
        )
        assertEquals(
            "t_day0_exact",
            ExternalScheduleReconciler.selectBestMatchingTask(
                typeName = "Dentist",
                expectedTimestampSeconds = expected,
                candidates = withExactTitleDay0,
                excludedIds = setOf("t_excluded"),
                zone = ist,
            )?.id,
        )

        // ±1 day match works when exact date is absent
        val minusOneDay = RemoteTask(
            id = "t_minus1",
            title = "Dentist (4:30 PM)",
            due = "2026-12-17T00:00:00.000Z",
            status = "needsAction",
        )
        assertEquals(
            "t_minus1",
            ExternalScheduleReconciler.selectBestMatchingTask(
                typeName = "Dentist",
                expectedTimestampSeconds = expected,
                candidates = listOf(minusOneDay),
                zone = ist,
            )?.id,
        )

        // Dates > 1 day away or blank typeName return null
        assertNull(
            ExternalScheduleReconciler.selectBestMatchingTask(
                typeName = "Dentist",
                expectedTimestampSeconds = expected,
                candidates = listOf(
                    RemoteTask(id = "t_minus2", title = "Dentist", due = "2026-12-16T00:00:00.000Z", status = "needsAction"),
                ),
                zone = ist,
            ),
        )
        assertNull(
            ExternalScheduleReconciler.selectBestMatchingTask(
                typeName = "   ",
                expectedTimestampSeconds = expected,
                candidates = withExactTitleDay0,
                zone = ist,
            ),
        )
    }

    // ---------------------------------------------------------------- GoogleTasksApi

    @Test
    fun `GoogleTasksApi listTasks parses items, sends expected query parameters, and handles empty response`(): Unit = runBlocking {
        val api = GoogleTasksApi(tokenProvider = { "tasks-token" }, baseUrl = baseUrl)

        server.enqueue(
            MockResponse().setBody(
                """{"kind":"tasks#tasks","items":[{"id":"t1","title":"Dentist","due":"2026-12-18T00:00:00.000Z","status":"needsAction","webViewLink":"https://tasks.google.com/task/t1"},{"id":"t2","title":"Dentist (4:30 PM)","notes":"Dr. Patel","due":"2026-12-19T00:00:00.000Z","status":"needsAction"}]}""",
            ),
        )
        val tasks = api.listTasks()
        assertEquals(2, tasks.size)
        assertEquals("t1", tasks[0].id)
        assertEquals("Dentist", tasks[0].title)
        assertEquals("2026-12-18T00:00:00.000Z", tasks[0].due)
        assertEquals("t2", tasks[1].id)
        assertEquals("Dentist (4:30 PM)", tasks[1].title)
        assertEquals("Dr. Patel", tasks[1].notes)

        val listReq = server.takeRequest()
        assertEquals("GET", listReq.method)
        assertEquals("/tasks/v1/lists/@default/tasks", listReq.requestUrl!!.encodedPath)
        assertEquals("false", listReq.requestUrl!!.queryParameter("showCompleted"))
        assertEquals("false", listReq.requestUrl!!.queryParameter("showDeleted"))
        assertEquals("100", listReq.requestUrl!!.queryParameter("maxResults"))
        assertEquals("Bearer tasks-token", listReq.getHeader("Authorization"))

        // Empty list payload (Google omits `items` when list is empty) and custom query parameters
        server.enqueue(MockResponse().setBody("""{"kind":"tasks#tasks"}"""))
        val empty = api.listTasks(showCompleted = true, maxResults = 25)
        assertTrue(empty.isEmpty())
        val customReq = server.takeRequest()
        assertEquals("true", customReq.requestUrl!!.queryParameter("showCompleted"))
        assertEquals("false", customReq.requestUrl!!.queryParameter("showDeleted"))
        assertEquals("25", customReq.requestUrl!!.queryParameter("maxResults"))
    }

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
    fun `showUpcomingEventAlert posts Done, Snooze 1h, and Postpone activity deep-link action`() {
        val app = org.robolectric.RuntimeEnvironment.getApplication() as FutureAlertTestApp
        org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val dentist = io.github.ddastoor.eventtracker.data.EventType("dentist", "Dentist", 0xFF7B4FC9, "🦷", true, 100)
        val event = Event(
            id = "e_alert_postpone",
            timestamp = io.github.ddastoor.eventtracker.data.nowEpochSeconds(),
            typeId = "dentist",
            note = "Semi-annual checkup",
        )

        io.github.ddastoor.eventtracker.reminders.ReminderNotifications.showUpcomingEventAlert(app, dentist, event)

        val nm = app.getSystemService(android.app.NotificationManager::class.java)
        val expectedNotifId = io.github.ddastoor.eventtracker.reminders.ReminderNotifications.upcomingNotificationId(event.id)
        val notification = org.robolectric.Shadows.shadowOf(nm).getNotification(expectedNotifId)
        assertNotNull("Expected upcoming alert notification to be posted", notification)
        assertEquals(io.github.ddastoor.eventtracker.reminders.ReminderNotifications.CHANNEL_UPCOMING, notification!!.channelId)

        val actions = notification.actions
        assertEquals(listOf("Done", "Snooze 1h", "Postpone"), actions.map { it.title.toString() })

        // Body tap opens MainActivity via eventtracker://event (view mode) directly (no trampoline)
        val openShadow = org.robolectric.Shadows.shadowOf(notification.contentIntent)
        assertTrue("Notification content intent must be an Activity PendingIntent", openShadow.isActivity)
        val openIntent = openShadow.savedIntent
        assertEquals(io.github.ddastoor.eventtracker.MainActivity::class.java.name, openIntent.component?.className)
        assertEquals(android.content.Intent.ACTION_VIEW, openIntent.action)
        assertEquals(EventDeepLink(event.id, openEditor = false), DeepLinkParser.parseEvent(openIntent.data))
        assertEquals(
            expectedNotifId,
            openIntent.getIntExtra(io.github.ddastoor.eventtracker.reminders.FutureEventAlertReceiver.EXTRA_NOTIFICATION_ID, -1),
        )

        // "Done" and "Snooze 1h" remain background BroadcastReceiver actions
        val doneShadow = org.robolectric.Shadows.shadowOf(actions[0].actionIntent)
        assertTrue(doneShadow.isBroadcast)
        assertEquals(
            io.github.ddastoor.eventtracker.reminders.FutureEventAlertReceiver.ACTION_DISMISS_FUTURE_ALERT,
            doneShadow.savedIntent.action,
        )
        assertEquals(
            expectedNotifId,
            doneShadow.savedIntent.getIntExtra(
                io.github.ddastoor.eventtracker.reminders.FutureEventAlertReceiver.EXTRA_NOTIFICATION_ID,
                -1,
            ),
        )

        val snoozeShadow = org.robolectric.Shadows.shadowOf(actions[1].actionIntent)
        assertTrue(snoozeShadow.isBroadcast)
        assertEquals(
            io.github.ddastoor.eventtracker.reminders.FutureEventAlertReceiver.ACTION_POSTPONE_FUTURE_EVENT,
            snoozeShadow.savedIntent.action,
        )
        assertEquals(
            event.id,
            snoozeShadow.savedIntent.getStringExtra(io.github.ddastoor.eventtracker.reminders.FutureEventAlertReceiver.EXTRA_EVENT_ID),
        )
        assertEquals(
            io.github.ddastoor.eventtracker.reminders.FutureEventAlertReceiver.DELAY_ONE_HOUR_SECONDS,
            snoozeShadow.savedIntent.getLongExtra(
                io.github.ddastoor.eventtracker.reminders.FutureEventAlertReceiver.EXTRA_DELAY_SECONDS,
                -1L,
            ),
        )

        // "Postpone" directly launches MainActivity via eventtracker://event?id=...&edit=true
        val postponeShadow = org.robolectric.Shadows.shadowOf(actions[2].actionIntent)
        assertTrue("Postpone action must use PendingIntent.getActivity (Android 12+ trampoline compliant)", postponeShadow.isActivity)
        val postponeIntent = postponeShadow.savedIntent
        assertEquals(io.github.ddastoor.eventtracker.MainActivity::class.java.name, postponeIntent.component?.className)
        assertEquals(android.content.Intent.ACTION_VIEW, postponeIntent.action)
        assertEquals(EventDeepLink(event.id, openEditor = true), DeepLinkParser.parseEvent(postponeIntent.data))
        assertEquals(
            expectedNotifId,
            postponeIntent.getIntExtra(
                io.github.ddastoor.eventtracker.reminders.FutureEventAlertReceiver.EXTRA_NOTIFICATION_ID,
                -1,
            ),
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

    @Test
    fun `unlinked save pops up Google Calendar, auto-links on pull with adjusted time, updates linked in-place, and respects calendarSyncEnabled false`() = runBlocking {
        val app = org.robolectric.RuntimeEnvironment.getApplication() as FutureAlertTestApp
        org.robolectric.Shadows.shadowOf(app).grantPermissions(
            android.Manifest.permission.READ_CALENDAR,
            android.Manifest.permission.WRITE_CALENDAR,
        )

        data class FakeCalRow(val id: Long, var title: String, var dtStart: Long, var deleted: Int = 0)
        val calRows = mutableMapOf<Long, FakeCalRow>()
        val insertedEvents = mutableListOf<android.content.ContentValues>()
        val updatedEvents = mutableListOf<Pair<Long, android.content.ContentValues>>()
        val deletedEventIds = mutableListOf<Long>()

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
                if (uri == android.provider.CalendarContract.Events.CONTENT_URI) {
                    val minMs = selectionArgs?.getOrNull(0)?.toLongOrNull() ?: Long.MIN_VALUE
                    val maxMs = selectionArgs?.getOrNull(1)?.toLongOrNull() ?: Long.MAX_VALUE
                    return android.database.MatrixCursor(
                        arrayOf(
                            android.provider.CalendarContract.Events._ID,
                            android.provider.CalendarContract.Events.TITLE,
                            android.provider.CalendarContract.Events.DTSTART,
                            android.provider.CalendarContract.Events.DELETED,
                        ),
                    ).apply {
                        for (row in calRows.values) {
                            if (row.deleted == 0 && row.dtStart in minMs..maxMs) {
                                addRow(arrayOf<Any>(row.id, row.title, row.dtStart, row.deleted))
                            }
                        }
                    }
                }
                if (uri.toString().startsWith("${android.provider.CalendarContract.Events.CONTENT_URI}/")) {
                    val rowId = android.content.ContentUris.parseId(uri)
                    return android.database.MatrixCursor(
                        arrayOf(
                            android.provider.CalendarContract.Events._ID,
                            android.provider.CalendarContract.Events.DTSTART,
                            android.provider.CalendarContract.Events.DELETED,
                        ),
                    ).apply {
                        calRows[rowId]?.let { row ->
                            addRow(arrayOf<Any>(row.id, row.dtStart, row.deleted))
                        }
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
                        val nextId = (calRows.keys.maxOrNull() ?: 800L) + 1L
                        calRows[nextId] = FakeCalRow(
                            id = nextId,
                            title = copy.getAsString(android.provider.CalendarContract.Events.TITLE).orEmpty(),
                            dtStart = copy.getAsLong(android.provider.CalendarContract.Events.DTSTART) ?: 0L,
                        )
                        android.content.ContentUris.withAppendedId(uri, nextId)
                    }
                    android.provider.CalendarContract.Reminders.CONTENT_URI ->
                        android.content.ContentUris.withAppendedId(uri, 1L)
                    else -> null
                }
            }

            override fun delete(uri: android.net.Uri, selection: String?, selectionArgs: Array<out String>?): Int {
                if (uri.toString().startsWith("${android.provider.CalendarContract.Events.CONTENT_URI}/")) {
                    val rowId = android.content.ContentUris.parseId(uri)
                    deletedEventIds += rowId
                    return if (calRows.remove(rowId) != null) 1 else 0
                }
                return 0
            }

            override fun update(
                uri: android.net.Uri,
                values: android.content.ContentValues?,
                selection: String?,
                selectionArgs: Array<out String>?,
            ): Int {
                if (uri.toString().startsWith("${android.provider.CalendarContract.Events.CONTENT_URI}/")) {
                    val rowId = android.content.ContentUris.parseId(uri)
                    val existing = calRows[rowId] ?: return 0
                    val copy = android.content.ContentValues(values)
                    updatedEvents += rowId to copy
                    copy.getAsLong(android.provider.CalendarContract.Events.DTSTART)?.let { existing.dtStart = it }
                    copy.getAsString(android.provider.CalendarContract.Events.TITLE)?.let { existing.title = it }
                    return 1
                }
                return 0
            }
        }
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(
            android.provider.CalendarContract.AUTHORITY,
            fakeCalendarProvider,
        )

        val container = app.container
        val repo = container.repository
        val dentist = io.github.ddastoor.eventtracker.data.EventType("dentist", "Dentist", 0xFF7B4FC9, "🦷", true, 100)
        repo.submit(io.github.ddastoor.eventtracker.data.Op.UpsertType(dentist))
        awaitCondition { repo.snapshot.value.type("dentist") != null }

        val originalTs = io.github.ddastoor.eventtracker.data.nowEpochSeconds() + 7_200L
        val newEvent = Event(id = "e_autolink_1", timestamp = originalTs, typeId = "dentist", note = "Dr. Patel")

        // 1. With calendarSyncEnabled = true & permissions granted, saving an UNLINKED future event
        //    must pop up Google Calendar (fallbackCalendarIntent = true), must NOT silently insert,
        //    and must record it for auto-linking.
        container.setCalendarSyncEnabled(true)
        val saveOutcome = container.saveEventWithExternalSync(
            event = newEvent,
            type = dentist,
            syncCalendar = true,
            syncTasks = false,
        )
        assertTrue("Expected Google Calendar composer popup for unlinked event", saveOutcome.fallbackCalendarIntent)
        org.junit.Assert.assertFalse("Must not silently insert into CalendarContract.Events", saveOutcome.calendarSynced)
        assertNull("New event must remain unlinked until saved in Google Calendar", saveOutcome.event.calendarEventId)
        assertTrue("Expected zero silent inserts into CalendarContract.Events", insertedEvents.isEmpty())
        assertTrue(
            "Expected event id to be tracked for auto-linking",
            "e_autolink_1" in container.pendingCalendarLinkIds(),
        )

        // 2. Simulate the user tapping Save in Google Calendar with start time adjusted +15 min.
        //    pullExternalScheduleChanges() auto-links calendarEventId and reconciles the new time.
        val userAdjustedTs = originalTs + 900L
        calRows[901L] = FakeCalRow(id = 901L, title = "Dentist", dtStart = userAdjustedTs * 1000L)

        val pulledCount = container.pullExternalScheduleChanges()
        assertEquals(1, pulledCount)
        awaitCondition {
            val saved = repo.snapshot.value.events.firstOrNull { it.id == "e_autolink_1" }
            saved?.calendarEventId == 901L && saved.timestamp == userAdjustedTs
        }
        val autoLinked = repo.snapshot.value.events.single { it.id == "e_autolink_1" }
        assertEquals(901L, autoLinked.calendarEventId)
        assertEquals(userAdjustedTs, autoLinked.timestamp)
        org.junit.Assert.assertFalse(
            "Auto-linked event id should be removed from pending links",
            "e_autolink_1" in container.pendingCalendarLinkIds(),
        )

        // 3. Editing that ALREADY-LINKED event with calendarSyncEnabled = true updates in-place (no duplicate insert).
        val editedTs = userAdjustedTs + 3_600L
        val editOutcome = container.saveEventWithExternalSync(
            event = autoLinked.copy(timestamp = editedTs, note = "Updated room 3"),
            type = dentist,
            syncCalendar = true,
            syncTasks = false,
        )
        assertTrue("Already-linked event should 2-way sync in-place", editOutcome.calendarSynced)
        org.junit.Assert.assertFalse("Already-linked event should not pop up duplicate composer", editOutcome.fallbackCalendarIntent)
        assertEquals(901L, editOutcome.event.calendarEventId)
        assertTrue("Expected zero Calendar inserts on in-place update", insertedEvents.isEmpty())
        assertEquals(1, updatedEvents.size)
        assertEquals(901L, updatedEvents.single().first)
        assertEquals(editedTs * 1000L, updatedEvents.single().second.getAsLong(android.provider.CalendarContract.Events.DTSTART))

        // 4. With calendarSyncEnabled = false (even though permissions are still granted!),
        //    saving NEVER silently writes to CalendarContract.Events and always pops up Google Calendar,
        //    and deleting NEVER deletes from CalendarContract.Events.
        container.setCalendarSyncEnabled(false)
        val unlinkedOff = Event(id = "e_sync_off", timestamp = originalTs + 14_400L, typeId = "dentist", note = "Sync OFF")
        val offUnlinkedOutcome = container.saveEventWithExternalSync(
            event = unlinkedOff,
            type = dentist,
            syncCalendar = true,
            syncTasks = false,
        )
        assertTrue(offUnlinkedOutcome.fallbackCalendarIntent)
        org.junit.Assert.assertFalse(offUnlinkedOutcome.calendarSynced)
        assertTrue(insertedEvents.isEmpty())
        org.junit.Assert.assertFalse("e_sync_off" in container.pendingCalendarLinkIds())

        val offLinkedOutcome = container.saveEventWithExternalSync(
            event = autoLinked.copy(timestamp = editedTs + 1_800L),
            type = dentist,
            syncCalendar = true,
            syncTasks = false,
        )
        assertTrue("Expected composer popup when calendarSyncEnabled is false", offLinkedOutcome.fallbackCalendarIntent)
        org.junit.Assert.assertFalse(offLinkedOutcome.calendarSynced)
        assertEquals("Expected no CalendarContract update when calendarSyncEnabled is false", 1, updatedEvents.size)
        assertTrue(insertedEvents.isEmpty())

        container.deleteEvent("e_autolink_1")
        awaitCondition { repo.snapshot.value.events.none { it.id == "e_autolink_1" } }
        Thread.sleep(100)
        assertTrue("deleteEvent must not delete Calendar row when calendarSyncEnabled is false", deletedEventIds.isEmpty())
    }

    private data class StrictCalEntry(
        val id: Long,
        val accountName: String,
        val accountType: String,
        val isPrimary: Int = 0,
        val accessLevel: Int = android.provider.CalendarContract.Calendars.CAL_ACCESS_OWNER,
        val visible: Int = 1,
        val syncEvents: Int = 1,
    )

    private data class StrictEventRow(
        val id: Long,
        var calendarId: Long,
        var title: String,
        var dtStart: Long,
        var dtEnd: Long? = null,
        var duration: String? = null,
        var rrule: String? = null,
        var rdate: String? = null,
        var allDay: Int = 0,
        var deleted: Int = 0,
        var status: Int = android.provider.CalendarContract.Events.STATUS_CONFIRMED,
        var hasAlarm: Int = 0,
    )

    private data class StrictReminderRow(
        val id: Long,
        val eventId: Long,
        val minutes: Int,
        val method: Int,
    )

    private fun createStrictFakeCalendarProvider(
        calendars: MutableList<StrictCalEntry>,
        events: MutableMap<Long, StrictEventRow>,
        reminders: MutableList<StrictReminderRow>,
        recordedUpdates: MutableList<Pair<Long, android.content.ContentValues>>,
    ): android.content.ContentProvider = object : android.content.ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(
            uri: android.net.Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): android.database.Cursor? {
            if (uri == android.provider.CalendarContract.Calendars.CONTENT_URI) {
                val filterId = if (selection?.contains("${android.provider.CalendarContract.Calendars._ID} = ?") == true) {
                    selectionArgs?.getOrNull(0)?.toLongOrNull()
                } else {
                    null
                }
                return android.database.MatrixCursor(
                    arrayOf(
                        android.provider.CalendarContract.Calendars._ID,
                        android.provider.CalendarContract.Calendars.ACCOUNT_NAME,
                        android.provider.CalendarContract.Calendars.ACCOUNT_TYPE,
                        android.provider.CalendarContract.Calendars.IS_PRIMARY,
                        android.provider.CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
                        android.provider.CalendarContract.Calendars.VISIBLE,
                        android.provider.CalendarContract.Calendars.SYNC_EVENTS,
                    ),
                ).apply {
                    for (cal in calendars) {
                        if (filterId != null && cal.id != filterId) continue
                        addRow(
                            arrayOf<Any>(
                                cal.id,
                                cal.accountName,
                                cal.accountType,
                                cal.isPrimary,
                                cal.accessLevel,
                                cal.visible,
                                cal.syncEvents,
                            ),
                        )
                    }
                }
            }
            if (uri == android.provider.CalendarContract.Events.CONTENT_URI) {
                val minMs = selectionArgs?.getOrNull(0)?.toLongOrNull() ?: Long.MIN_VALUE
                val maxMs = selectionArgs?.getOrNull(1)?.toLongOrNull() ?: Long.MAX_VALUE
                return android.database.MatrixCursor(
                    arrayOf(
                        android.provider.CalendarContract.Events._ID,
                        android.provider.CalendarContract.Events.TITLE,
                        android.provider.CalendarContract.Events.DTSTART,
                        android.provider.CalendarContract.Events.DELETED,
                        android.provider.CalendarContract.Events.STATUS,
                        android.provider.CalendarContract.Events.CALENDAR_ID,
                        android.provider.CalendarContract.Events.RRULE,
                        android.provider.CalendarContract.Events.RDATE,
                    ),
                ).apply {
                    for (row in events.values) {
                        if (row.dtStart in minMs..maxMs) {
                            addRow(
                                arrayOf<Any?>(
                                    row.id,
                                    row.title,
                                    row.dtStart,
                                    row.deleted,
                                    row.status,
                                    row.calendarId,
                                    row.rrule,
                                    row.rdate,
                                ),
                            )
                        }
                    }
                }
            }
            if (uri.toString().startsWith("${android.provider.CalendarContract.Events.CONTENT_URI}/")) {
                val rowId = android.content.ContentUris.parseId(uri)
                return android.database.MatrixCursor(
                    arrayOf(
                        android.provider.CalendarContract.Events._ID,
                        android.provider.CalendarContract.Events.CALENDAR_ID,
                        android.provider.CalendarContract.Events.DTSTART,
                        android.provider.CalendarContract.Events.DTEND,
                        android.provider.CalendarContract.Events.DURATION,
                        android.provider.CalendarContract.Events.RRULE,
                        android.provider.CalendarContract.Events.RDATE,
                        android.provider.CalendarContract.Events.ALL_DAY,
                        android.provider.CalendarContract.Events.DELETED,
                        android.provider.CalendarContract.Events.STATUS,
                        android.provider.CalendarContract.Events.HAS_ALARM,
                    ),
                ).apply {
                    events[rowId]?.let { row ->
                        addRow(
                            arrayOf<Any?>(
                                row.id,
                                row.calendarId,
                                row.dtStart,
                                row.dtEnd,
                                row.duration,
                                row.rrule,
                                row.rdate,
                                row.allDay,
                                row.deleted,
                                row.status,
                                row.hasAlarm,
                            ),
                        )
                    }
                }
            }
            if (uri == android.provider.CalendarContract.Reminders.CONTENT_URI) {
                val eventId = selectionArgs?.getOrNull(0)?.toLongOrNull()
                return android.database.MatrixCursor(
                    arrayOf(
                        android.provider.CalendarContract.Reminders._ID,
                        android.provider.CalendarContract.Reminders.EVENT_ID,
                        android.provider.CalendarContract.Reminders.MINUTES,
                        android.provider.CalendarContract.Reminders.METHOD,
                    ),
                ).apply {
                    for (rem in reminders) {
                        if (eventId == null || rem.eventId == eventId) {
                            addRow(arrayOf<Any>(rem.id, rem.eventId, rem.minutes, rem.method))
                        }
                    }
                }
            }
            return null
        }

        override fun getType(uri: android.net.Uri): String? = null

        override fun insert(uri: android.net.Uri, values: android.content.ContentValues?): android.net.Uri? {
            val copy = android.content.ContentValues(values)
            if (uri == android.provider.CalendarContract.Reminders.CONTENT_URI) {
                val nextId = (reminders.maxOfOrNull { it.id } ?: 0L) + 1L
                reminders += StrictReminderRow(
                    id = nextId,
                    eventId = copy.getAsLong(android.provider.CalendarContract.Reminders.EVENT_ID) ?: -1L,
                    minutes = copy.getAsInteger(android.provider.CalendarContract.Reminders.MINUTES) ?: 0,
                    method = copy.getAsInteger(android.provider.CalendarContract.Reminders.METHOD) ?: 0,
                )
                return android.content.ContentUris.withAppendedId(uri, nextId)
            }
            return null
        }

        override fun delete(uri: android.net.Uri, selection: String?, selectionArgs: Array<out String>?): Int {
            if (uri == android.provider.CalendarContract.Reminders.CONTENT_URI) {
                val eventId = selectionArgs?.getOrNull(0)?.toLongOrNull() ?: return 0
                val before = reminders.size
                reminders.removeAll { it.eventId == eventId }
                return before - reminders.size
            }
            return 0
        }

        override fun update(
            uri: android.net.Uri,
            values: android.content.ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            if (!uri.toString().startsWith("${android.provider.CalendarContract.Events.CONTENT_URI}/")) return 0
            val rowId = android.content.ContentUris.parseId(uri)
            val existing = events[rowId] ?: return 0
            if (selection != null && selection.contains("!= 1") && existing.deleted == 1) {
                return 0
            }
            val copy = android.content.ContentValues(values)

            // Enforce Android CalendarProvider2 strict invariants!
            val mergedDtStart = if (copy.containsKey(android.provider.CalendarContract.Events.DTSTART)) {
                copy.getAsLong(android.provider.CalendarContract.Events.DTSTART) ?: existing.dtStart
            } else {
                existing.dtStart
            }
            val mergedDtEnd = if (copy.containsKey(android.provider.CalendarContract.Events.DTEND)) {
                copy.getAsLong(android.provider.CalendarContract.Events.DTEND)
            } else {
                existing.dtEnd
            }
            val mergedDuration = if (copy.containsKey(android.provider.CalendarContract.Events.DURATION)) {
                copy.getAsString(android.provider.CalendarContract.Events.DURATION)
            } else {
                existing.duration
            }
            val mergedAllDay = if (copy.containsKey(android.provider.CalendarContract.Events.ALL_DAY)) {
                copy.getAsInteger(android.provider.CalendarContract.Events.ALL_DAY) ?: 0
            } else {
                existing.allDay
            }
            if (mergedDtEnd != null && !mergedDuration.isNullOrBlank()) {
                throw IllegalArgumentException("Cannot specify both DTEND and DURATION")
            }
            val isRecurring = !existing.rrule.isNullOrBlank() || !existing.rdate.isNullOrBlank()
            if (isRecurring && mergedDtEnd != null) {
                throw IllegalArgumentException("Recurring event cannot have DTEND")
            }
            if (mergedAllDay == 1 && mergedDtStart % 86_400_000L != 0L) {
                throw IllegalArgumentException("All day events must start at midnight UTC")
            }

            recordedUpdates += rowId to copy
            existing.dtStart = mergedDtStart
            existing.dtEnd = mergedDtEnd
            existing.duration = mergedDuration
            existing.allDay = mergedAllDay
            copy.getAsString(android.provider.CalendarContract.Events.TITLE)?.let { existing.title = it }
            copy.getAsInteger(android.provider.CalendarContract.Events.HAS_ALARM)?.let { existing.hasAlarm = it }
            return 1
        }
    }

    @Test
    fun `postponing synced event by 5 minutes preserves custom duration, clears DURATION and ALL_DAY, requests sync, and preserves custom reminders`() {
        val app = org.robolectric.RuntimeEnvironment.getApplication() as FutureAlertTestApp
        org.robolectric.Shadows.shadowOf(app).grantPermissions(
            android.Manifest.permission.READ_CALENDAR,
            android.Manifest.permission.WRITE_CALENDAR,
        )

        val baseStartSec = io.github.ddastoor.eventtracker.data.nowEpochSeconds() + 3_600L
        val baseStartMs = baseStartSec * 1000L
        val customDurationMs = 1_800_000L // 30-minute appointment
        val calendars = mutableListOf(
            StrictCalEntry(
                id = 20L,
                accountName = "me@gmail.com",
                accountType = CalendarSyncManager.GOOGLE_ACCOUNT_TYPE,
                isPrimary = 1,
            ),
        )
        // Event 101 has custom 30m duration, stale DURATION + ALL_DAY = 1, and a custom 15-min reminder
        // Event 102 has zero reminders -> should receive 0-min METHOD_ALERT reminder on update
        val events = mutableMapOf(
            101L to StrictEventRow(
                id = 101L,
                calendarId = 20L,
                title = "Dentist",
                dtStart = baseStartMs,
                dtEnd = baseStartMs + customDurationMs,
                duration = "PT1800S",
                allDay = 1,
                hasAlarm = 1,
            ),
            102L to StrictEventRow(
                id = 102L,
                calendarId = 20L,
                title = "Dentist",
                dtStart = baseStartMs,
                dtEnd = baseStartMs + customDurationMs,
                hasAlarm = 0,
            ),
        )
        val reminders = mutableListOf(
            StrictReminderRow(
                id = 1L,
                eventId = 101L,
                minutes = 15,
                method = android.provider.CalendarContract.Reminders.METHOD_ALERT,
            ),
        )
        val recordedUpdates = mutableListOf<Pair<Long, android.content.ContentValues>>()
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(
            android.provider.CalendarContract.AUTHORITY,
            createStrictFakeCalendarProvider(calendars, events, reminders, recordedUpdates),
        )

        val dentist = io.github.ddastoor.eventtracker.data.EventType("dentist", "Dentist", 0xFF7B4FC9, "🦷", true, 100)
        val postponedSec = baseStartSec + 300L // +5 minutes!

        // 1. Update event 101 (+5 min) -> preserves 30-min duration, clears DURATION & ALL_DAY, preserves 15-min reminder, requests sync
        val result101 = CalendarSyncManager.upsertCalendarEventDetailed(
            context = app,
            accountEmail = "me@gmail.com",
            type = dentist,
            event = Event("e101", postponedSec, "dentist", note = "Running 5m late", calendarEventId = 101L),
        )
        assertEquals(101L, result101.calendarEventId)
        assertTrue(result101.updatedInPlace)
        org.junit.Assert.assertFalse(result101.rowMissingOrDeleted)
        assertTrue("Expected ContentResolver.requestSync to be triggered", result101.syncRequested)

        val update101 = recordedUpdates.single { it.first == 101L }.second
        assertEquals(baseStartMs + 300_000L, update101.getAsLong(android.provider.CalendarContract.Events.DTSTART))
        assertEquals(
            baseStartMs + 300_000L + customDurationMs,
            update101.getAsLong(android.provider.CalendarContract.Events.DTEND),
        )
        assertTrue(
            "DURATION key must be explicitly nulled on non-recurring update",
            update101.containsKey(android.provider.CalendarContract.Events.DURATION) &&
                update101.get(android.provider.CalendarContract.Events.DURATION) == null,
        )
        assertEquals(0, update101.getAsInteger(android.provider.CalendarContract.Events.ALL_DAY))
        assertEquals(1, update101.getAsInteger(android.provider.CalendarContract.Events.HAS_ALARM))
        // Custom 15-min reminder preserved untouched!
        val rem101 = reminders.filter { it.eventId == 101L }
        assertEquals(1, rem101.size)
        assertEquals(15, rem101.single().minutes)

        // 2. Update event 102 (which had ZERO reminders) -> receives 0-min METHOD_ALERT reminder
        val result102 = CalendarSyncManager.upsertCalendarEventDetailed(
            context = app,
            accountEmail = "me@gmail.com",
            type = dentist,
            event = Event("e102", postponedSec, "dentist", note = "No prior reminder", calendarEventId = 102L),
        )
        assertEquals(102L, result102.calendarEventId)
        val rem102 = reminders.filter { it.eventId == 102L }
        assertEquals(1, rem102.size)
        assertEquals(0, rem102.single().minutes)
        assertEquals(android.provider.CalendarContract.Reminders.METHOD_ALERT, rem102.single().method)
    }

    @Test
    fun `updating recurring linked event sets DURATION and nulls DTEND without IllegalArgumentException`() {
        val app = org.robolectric.RuntimeEnvironment.getApplication() as FutureAlertTestApp
        org.robolectric.Shadows.shadowOf(app).grantPermissions(
            android.Manifest.permission.READ_CALENDAR,
            android.Manifest.permission.WRITE_CALENDAR,
        )

        val baseStartSec = io.github.ddastoor.eventtracker.data.nowEpochSeconds() + 3_600L
        val calendars = mutableListOf(
            StrictCalEntry(
                id = 20L,
                accountName = "me@gmail.com",
                accountType = CalendarSyncManager.GOOGLE_ACCOUNT_TYPE,
                isPrimary = 1,
            ),
        )
        val events = mutableMapOf(
            201L to StrictEventRow(
                id = 201L,
                calendarId = 20L,
                title = "Standup",
                dtStart = baseStartSec * 1000L,
                dtEnd = null,
                duration = "PT900S",
                rrule = "FREQ=WEEKLY;BYDAY=MO",
            ),
        )
        val reminders = mutableListOf<StrictReminderRow>()
        val recordedUpdates = mutableListOf<Pair<Long, android.content.ContentValues>>()
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(
            android.provider.CalendarContract.AUTHORITY,
            createStrictFakeCalendarProvider(calendars, events, reminders, recordedUpdates),
        )

        val standup = io.github.ddastoor.eventtracker.data.EventType("standup", "Standup", 0xFF1E5AA8, "🗓️", true, 100)
        val postponedSec = baseStartSec + 300L

        val result = CalendarSyncManager.upsertCalendarEventDetailed(
            context = app,
            accountEmail = "me@gmail.com",
            type = standup,
            event = Event("e_rec_1", postponedSec, "standup", calendarEventId = 201L),
        )
        assertEquals(201L, result.calendarEventId)
        assertTrue(result.updatedInPlace)
        val updateValues = recordedUpdates.single().second
        assertEquals("PT900S", updateValues.getAsString(android.provider.CalendarContract.Events.DURATION))
        assertTrue(
            "DTEND key must be explicitly nulled on recurring update",
            updateValues.containsKey(android.provider.CalendarContract.Events.DTEND) &&
                updateValues.get(android.provider.CalendarContract.Events.DTEND) == null,
        )
        assertEquals(postponedSec * 1000L, events[201L]!!.dtStart)
        assertNull(events[201L]!!.dtEnd)
        assertEquals("PT900S", events[201L]!!.duration)
    }

    @Test
    fun `updating soft-deleted or canceled linked calendar row clears stale link, skips tombstone update, and falls back to composer`() = runBlocking {
        val app = org.robolectric.RuntimeEnvironment.getApplication() as FutureAlertTestApp
        org.robolectric.Shadows.shadowOf(app).grantPermissions(
            android.Manifest.permission.READ_CALENDAR,
            android.Manifest.permission.WRITE_CALENDAR,
        )

        val baseStartSec = io.github.ddastoor.eventtracker.data.nowEpochSeconds() + 3_600L
        val calendars = mutableListOf(
            StrictCalEntry(
                id = 20L,
                accountName = "me@gmail.com",
                accountType = CalendarSyncManager.GOOGLE_ACCOUNT_TYPE,
                isPrimary = 1,
            ),
        )
        val events = mutableMapOf(
            301L to StrictEventRow(
                id = 301L,
                calendarId = 20L,
                title = "Dentist",
                dtStart = baseStartSec * 1000L,
                dtEnd = (baseStartSec + 3600L) * 1000L,
                deleted = 1,
            ),
            302L to StrictEventRow(
                id = 302L,
                calendarId = 20L,
                title = "Dentist",
                dtStart = baseStartSec * 1000L,
                dtEnd = (baseStartSec + 3600L) * 1000L,
                deleted = 0,
                status = android.provider.CalendarContract.Events.STATUS_CANCELED,
            ),
        )
        val reminders = mutableListOf<StrictReminderRow>()
        val recordedUpdates = mutableListOf<Pair<Long, android.content.ContentValues>>()
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(
            android.provider.CalendarContract.AUTHORITY,
            createStrictFakeCalendarProvider(calendars, events, reminders, recordedUpdates),
        )

        val dentist = io.github.ddastoor.eventtracker.data.EventType("dentist", "Dentist", 0xFF7B4FC9, "🦷", true, 100)
        val container = app.container
        container.repository.submit(io.github.ddastoor.eventtracker.data.Op.UpsertType(dentist))
        awaitCondition { container.repository.snapshot.value.type("dentist") != null }
        container.setCalendarSyncEnabled(true)

        // 1. Direct upsert on DELETED = 1 tombstone returns rowMissingOrDeleted without mutating provider
        val deletedDirect = CalendarSyncManager.upsertCalendarEventDetailed(
            context = app,
            accountEmail = "me@gmail.com",
            type = dentist,
            event = Event("e_del", baseStartSec + 300L, "dentist", calendarEventId = 301L),
        )
        assertNull(deletedDirect.calendarEventId)
        assertTrue(deletedDirect.rowMissingOrDeleted)
        assertTrue("Must not update tombstone row", recordedUpdates.isEmpty())

        // 2. Direct upsert on STATUS_CANCELED returns rowMissingOrDeleted without mutating provider
        val canceledDirect = CalendarSyncManager.upsertCalendarEventDetailed(
            context = app,
            accountEmail = "me@gmail.com",
            type = dentist,
            event = Event("e_can", baseStartSec + 300L, "dentist", calendarEventId = 302L),
        )
        assertNull(canceledDirect.calendarEventId)
        assertTrue(canceledDirect.rowMissingOrDeleted)
        assertTrue("Must not update canceled row", recordedUpdates.isEmpty())

        // 3. saveEventWithExternalSync clears stale calendarEventId, sets calendarSynced=false, fallbackCalendarIntent=true
        val outcome = container.saveEventWithExternalSync(
            event = Event("e_tombstone", baseStartSec + 300L, "dentist", calendarEventId = 301L),
            type = dentist,
            syncCalendar = true,
            syncTasks = false,
        )
        org.junit.Assert.assertFalse(outcome.calendarSynced)
        assertTrue(outcome.fallbackCalendarIntent)
        assertNull("Stale calendarEventId must be cleared", outcome.event.calendarEventId)
        assertTrue("Should queue pending auto-link for re-linking", "e_tombstone" in container.pendingCalendarLinkIds())
        awaitCondition {
            val saved = container.repository.snapshot.value.events.firstOrNull { it.id == "e_tombstone" }
            saved != null && saved.calendarEventId == null
        }

        // 4. pullExternalScheduleChanges also detects STATUS_CANCELED and clears stale link
        container.repository.submit(
            io.github.ddastoor.eventtracker.data.Op.UpsertEvent(
                Event("e_canceled_pull", baseStartSec, "dentist", calendarEventId = 302L),
            ),
        )
        awaitCondition {
            container.repository.snapshot.value.events.any { it.id == "e_canceled_pull" && it.calendarEventId == 302L }
        }
        container.pullExternalScheduleChanges()
        awaitCondition {
            container.repository.snapshot.value.events.firstOrNull { it.id == "e_canceled_pull" }?.calendarEventId == null
        }
    }

    @Test
    fun `saveEventWithExternalSync with syncCalendar false on linked event does not push to Calendar`() = runBlocking {
        val app = org.robolectric.RuntimeEnvironment.getApplication() as FutureAlertTestApp
        org.robolectric.Shadows.shadowOf(app).grantPermissions(
            android.Manifest.permission.READ_CALENDAR,
            android.Manifest.permission.WRITE_CALENDAR,
        )

        val baseStartSec = io.github.ddastoor.eventtracker.data.nowEpochSeconds() + 3_600L
        val calendars = mutableListOf(
            StrictCalEntry(
                id = 20L,
                accountName = "me@gmail.com",
                accountType = CalendarSyncManager.GOOGLE_ACCOUNT_TYPE,
                isPrimary = 1,
            ),
        )
        val events = mutableMapOf(
            401L to StrictEventRow(
                id = 401L,
                calendarId = 20L,
                title = "Dentist",
                dtStart = baseStartSec * 1000L,
                dtEnd = (baseStartSec + 3600L) * 1000L,
            ),
        )
        val recordedUpdates = mutableListOf<Pair<Long, android.content.ContentValues>>()
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(
            android.provider.CalendarContract.AUTHORITY,
            createStrictFakeCalendarProvider(calendars, events, mutableListOf(), recordedUpdates),
        )

        val dentist = io.github.ddastoor.eventtracker.data.EventType("dentist", "Dentist", 0xFF7B4FC9, "🦷", true, 100)
        val container = app.container
        container.repository.submit(io.github.ddastoor.eventtracker.data.Op.UpsertType(dentist))
        awaitCondition { container.repository.snapshot.value.type("dentist") != null }
        container.setCalendarSyncEnabled(true)

        val outcome = container.saveEventWithExternalSync(
            event = Event("e_no_push", baseStartSec + 300L, "dentist", calendarEventId = 401L),
            type = dentist,
            syncCalendar = false,
            syncTasks = false,
        )
        org.junit.Assert.assertFalse(outcome.calendarSynced)
        org.junit.Assert.assertFalse(outcome.fallbackCalendarIntent)
        assertEquals(401L, outcome.event.calendarEventId)
        assertTrue("Calendar must NOT be updated when syncCalendar is false", recordedUpdates.isEmpty())
    }

    @Test
    fun `findPrimaryCalendarId ranks Google primary calendar ahead of local, read-only, hidden, and unsynced calendars`() {
        val app = org.robolectric.RuntimeEnvironment.getApplication() as FutureAlertTestApp
        val calendars = mutableListOf(
            // Local primary calendar — must lose to com.google
            StrictCalEntry(id = 1L, accountName = "local", accountType = android.provider.CalendarContract.ACCOUNT_TYPE_LOCAL, isPrimary = 1),
            // Read-only Google calendar — must be skipped
            StrictCalEntry(
                id = 2L,
                accountName = "me@gmail.com",
                accountType = CalendarSyncManager.GOOGLE_ACCOUNT_TYPE,
                isPrimary = 1,
                accessLevel = android.provider.CalendarContract.Calendars.CAL_ACCESS_READ,
            ),
            // Unsynced Google calendar — must be skipped
            StrictCalEntry(
                id = 3L,
                accountName = "me@gmail.com",
                accountType = CalendarSyncManager.GOOGLE_ACCOUNT_TYPE,
                isPrimary = 1,
                syncEvents = 0,
            ),
            // Secondary writable Google calendar for account
            StrictCalEntry(id = 4L, accountName = "me@gmail.com", accountType = CalendarSyncManager.GOOGLE_ACCOUNT_TYPE, isPrimary = 0),
            // Primary writable synced Google calendar for signed-in account — must win!
            StrictCalEntry(id = 5L, accountName = "me@gmail.com", accountType = CalendarSyncManager.GOOGLE_ACCOUNT_TYPE, isPrimary = 1),
        )
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(
            android.provider.CalendarContract.AUTHORITY,
            createStrictFakeCalendarProvider(calendars, mutableMapOf(), mutableListOf(), mutableListOf()),
        )

        assertEquals(5L, CalendarSyncManager.findPrimaryCalendarId(app.contentResolver, "me@gmail.com"))
        // If another email is passed, still prefers Google primary (5L) over local primary (1L)
        assertEquals(5L, CalendarSyncManager.findPrimaryCalendarId(app.contentResolver, "other@gmail.com"))
    }

    @Test
    fun `FutureEventAlertReceiver postponement shifts past event from now and keeps updated future alarm scheduled`() {
        val app = org.robolectric.RuntimeEnvironment.getApplication() as FutureAlertTestApp
        val repo = app.container.repository
        val nowBefore = io.github.ddastoor.eventtracker.data.nowEpochSeconds()
        val twoHoursAgo = nowBefore - 7_200L
        val dentist = io.github.ddastoor.eventtracker.data.EventType("dentist", "Dentist", 0xFF7B4FC9, "🦷", true, 100)
        val pastEvent = Event(id = "e_past_snooze", timestamp = twoHoursAgo, typeId = "dentist", note = "Late snooze")

        repo.submit(io.github.ddastoor.eventtracker.data.Op.UpsertType(dentist))
        repo.submit(io.github.ddastoor.eventtracker.data.Op.UpsertEvent(pastEvent))
        awaitCondition { repo.snapshot.value.events.any { it.id == "e_past_snooze" } }

        val receiver = io.github.ddastoor.eventtracker.reminders.FutureEventAlertReceiver()
        receiver.onReceive(
            app,
            android.content.Intent(io.github.ddastoor.eventtracker.reminders.FutureEventAlertReceiver.ACTION_POSTPONE_FUTURE_EVENT).apply {
                putExtra(io.github.ddastoor.eventtracker.reminders.FutureEventAlertReceiver.EXTRA_EVENT_ID, "e_past_snooze")
                putExtra(io.github.ddastoor.eventtracker.reminders.FutureEventAlertReceiver.EXTRA_DELAY_SECONDS, 3_600L)
                putExtra(io.github.ddastoor.eventtracker.reminders.FutureEventAlertReceiver.EXTRA_NOTIFICATION_ID, 70_099)
            },
        )

        awaitCondition {
            val updated = repo.snapshot.value.events.firstOrNull { it.id == "e_past_snooze" }
            updated != null && updated.timestamp >= nowBefore + 3_590L
        }
        val postponed = repo.snapshot.value.events.single { it.id == "e_past_snooze" }
        assertTrue(
            "Snoozing a past notification must schedule at least now + 1h, not oldTs + 1h",
            postponed.timestamp >= nowBefore + 3_590L,
        )

        val am = app.getSystemService(android.app.AlarmManager::class.java)
        val scheduled = org.robolectric.Shadows.shadowOf(am).scheduledAlarms
        assertTrue(
            "Updated future alarm must remain scheduled at the postponed timestamp",
            scheduled.any { it.triggerAtMs == postponed.timestamp * 1000L },
        )
    }

    @Test
    fun `pending Calendar save auto-links Google Task created in Calendar Task tab with single lazy listTasks call and preserves googleTaskId on edit`() = runBlocking {
        val app = org.robolectric.RuntimeEnvironment.getApplication() as FutureAlertTestApp
        org.robolectric.Shadows.shadowOf(app).grantPermissions(
            android.Manifest.permission.READ_CALENDAR,
            android.Manifest.permission.WRITE_CALENDAR,
        )
        // Empty Calendar provider: user chose the Task tab in Google Calendar, so no Calendar event row exists.
        val calendars = mutableListOf(
            StrictCalEntry(
                id = 20L,
                accountName = "me@gmail.com",
                accountType = CalendarSyncManager.GOOGLE_ACCOUNT_TYPE,
                isPrimary = 1,
            ),
        )
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(
            android.provider.CalendarContract.AUTHORITY,
            createStrictFakeCalendarProvider(calendars, mutableMapOf(), mutableListOf(), mutableListOf()),
        )

        val zone = ZoneId.systemDefault()
        val baseDate = java.time.LocalDate.now(zone).plusDays(3)
        val tsA = baseDate.atTime(10, 15, 0).atZone(zone).toEpochSecond()
        val tsB = baseDate.atTime(15, 45, 0).atZone(zone).toEpochSecond()
        val nextDayB = baseDate.plusDays(1)
        val expectedShiftedTsB = nextDayB.atTime(15, 45, 0).atZone(zone).toEpochSecond()
        val postponedDateA = baseDate.plusDays(3)
        val expectedPostponedTsA = postponedDateA.atTime(10, 15, 0).atZone(zone).toEpochSecond()

        var listTasksCalls = 0
        var getTaskCalls = 0
        var patchTaskCalls = 0
        var taskADueIso = "${baseDate}T00:00:00.000Z"
        val taskBDueIso = "${nextDayB}T00:00:00.000Z"

        val mockServer = MockWebServer().apply {
            dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                    val path = request.requestUrl?.encodedPath.orEmpty()
                    return when {
                        request.method == "GET" && path == "/tasks/v1/lists/@default/tasks" -> {
                            listTasksCalls++
                            MockResponse().setBody(
                                """{"items":[{"id":"gtask_a","title":"Dentist","due":"$taskADueIso","status":"needsAction"},{"id":"gtask_b","title":"Haircut (3:45 PM)","due":"$taskBDueIso","status":"needsAction"}]}""",
                            )
                        }
                        request.method == "GET" && path == "/tasks/v1/lists/@default/tasks/gtask_a" -> {
                            getTaskCalls++
                            MockResponse().setBody(
                                """{"id":"gtask_a","title":"Dentist","due":"$taskADueIso","status":"needsAction"}""",
                            )
                        }
                        request.method == "GET" && path == "/tasks/v1/lists/@default/tasks/gtask_b" -> {
                            getTaskCalls++
                            MockResponse().setBody(
                                """{"id":"gtask_b","title":"Haircut (3:45 PM)","due":"$taskBDueIso","status":"needsAction"}""",
                            )
                        }
                        request.method == "PATCH" && path == "/tasks/v1/lists/@default/tasks/gtask_a" -> {
                            patchTaskCalls++
                            MockResponse().setBody(
                                """{"id":"gtask_a","title":"Dentist (10:15 AM)","notes":"Updated note","due":"$taskADueIso","status":"needsAction"}""",
                            )
                        }
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            start()
        }

        try {
            val container = app.container
            val repo = container.repository
            container.tasksApi = GoogleTasksApi(
                tokenProvider = { "mock-token" },
                baseUrl = mockServer.url("/tasks/v1").toString().trimEnd('/'),
            )
            container.setCalendarSyncEnabled(true)
            container.setTasksSyncEnabled(true)

            val dentist = io.github.ddastoor.eventtracker.data.EventType("dentist", "Dentist", 0xFF7B4FC9, "🦷", true, 100)
            val haircut = io.github.ddastoor.eventtracker.data.EventType("haircut", "Haircut", 0xFF1E5AA8, "✂️", true, 101)
            repo.submit(io.github.ddastoor.eventtracker.data.Op.UpsertType(dentist))
            repo.submit(io.github.ddastoor.eventtracker.data.Op.UpsertType(haircut))
            awaitCondition { repo.snapshot.value.type("dentist") != null && repo.snapshot.value.type("haircut") != null }

            val outA = container.saveEventWithExternalSync(
                event = Event("e_task_a", tsA, "dentist", note = "Checkup"),
                type = dentist,
                syncCalendar = true,
            )
            val outB = container.saveEventWithExternalSync(
                event = Event("e_task_b", tsB, "haircut", note = "Trim"),
                type = haircut,
                syncCalendar = true,
            )
            assertTrue(outA.fallbackCalendarIntent)
            assertTrue(outB.fallbackCalendarIntent)
            assertTrue("e_task_a" in container.pendingCalendarLinkIds())
            assertTrue("e_task_b" in container.pendingCalendarLinkIds())

            // Pull #1: falls back from Calendar (no match) to lazy single listTasks call -> auto-links both!
            val pull1Updated = container.pullExternalScheduleChanges()
            assertEquals("Only e_task_b shifted by +1d during auto-link", 1, pull1Updated)
            assertEquals("listTasks must be called lazily ONCE per pull", 1, listTasksCalls)
            assertEquals("Just-linked tasks must not trigger redundant getTask on the same pull", 0, getTaskCalls)

            awaitCondition {
                val snap = repo.snapshot.value
                snap.events.firstOrNull { it.id == "e_task_a" }?.googleTaskId == "gtask_a" &&
                    snap.events.firstOrNull { it.id == "e_task_b" }?.googleTaskId == "gtask_b"
            }
            assertEquals(tsA, repo.snapshot.value.events.single { it.id == "e_task_a" }.timestamp)
            assertEquals(expectedShiftedTsB, repo.snapshot.value.events.single { it.id == "e_task_b" }.timestamp)
            assertTrue("Pending links must be cleared after auto-linking", container.pendingCalendarLinkIds().isEmpty())

            // Pull #2: Subsequent pull polls getTask on both linked tasks and reconciles +3d postponement on gtask_a
            taskADueIso = "${postponedDateA}T00:00:00.000Z"
            val pull2Updated = container.pullExternalScheduleChanges()
            assertEquals(1, pull2Updated)
            assertEquals("No pending links left -> listTasks must NOT be called again", 1, listTasksCalls)
            assertEquals(2, getTaskCalls)

            awaitCondition {
                repo.snapshot.value.events.firstOrNull { it.id == "e_task_a" }?.timestamp == expectedPostponedTsA
            }

            // Editing the already-linked task event pushes PATCH to Google Tasks and preserves googleTaskId
            val linkedA = repo.snapshot.value.events.single { it.id == "e_task_a" }
            val editOutcome = container.saveEventWithExternalSync(
                event = linkedA.copy(note = "Updated note"),
                type = dentist,
                syncCalendar = false,
            )
            assertTrue(editOutcome.tasksSynced)
            assertEquals("gtask_a", editOutcome.event.googleTaskId)
            assertEquals(1, patchTaskCalls)
        } finally {
            mockServer.shutdown()
        }
    }
}
