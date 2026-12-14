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

    // ---------------------------------------------------------------- GoogleTasksApi

    @Test
    fun `GoogleTasksApi createTask, updateTask, getTask, and deleteTask`(): Unit = runBlocking {
        val api = GoogleTasksApi(tokenProvider = { "tasks-token" }, baseUrl = baseUrl)

        server.enqueue(
            MockResponse().setBody(
                """{"id":"task_abc","title":"Dentist","notes":"Dr. Patel","due":"2026-12-18T00:00:00.000Z","status":"needsAction"}""",
            ),
        )
        val created = api.createTask("Dentist", "Dr. Patel", "2026-12-18T00:00:00.000Z")
        assertEquals("task_abc", created.id)
        assertEquals("Dentist", created.title)
        assertEquals("2026-12-18T00:00:00.000Z", created.due)
        val createReq = server.takeRequest()
        assertEquals("POST", createReq.method)
        assertEquals("/tasks/v1/lists/@default/tasks", createReq.requestUrl!!.encodedPath)
        assertEquals("Bearer tasks-token", createReq.getHeader("Authorization"))
        assertTrue(createReq.body.readUtf8().contains(""""due":"2026-12-18T00:00:00.000Z""""))

        server.enqueue(
            MockResponse().setBody(
                """{"id":"task_abc","title":"Dentist","notes":"Postponed","due":"2026-12-22T00:00:00.000Z","status":"needsAction"}""",
            ),
        )
        val updated = api.updateTask("task_abc", "Dentist", "Postponed", "2026-12-22T00:00:00.000Z")
        assertEquals("2026-12-22T00:00:00.000Z", updated.due)
        val updateReq = server.takeRequest()
        assertEquals("PATCH", updateReq.method)
        assertEquals("/tasks/v1/lists/@default/tasks/task_abc", updateReq.requestUrl!!.encodedPath)

        server.enqueue(
            MockResponse().setBody(
                """{"id":"task_abc","title":"Dentist","due":"2026-12-22T00:00:00.000Z","status":"needsAction"}""",
            ),
        )
        val fetched = api.getTask("task_abc")
        assertNotNull(fetched)
        assertEquals("2026-12-22T00:00:00.000Z", fetched!!.due)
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
