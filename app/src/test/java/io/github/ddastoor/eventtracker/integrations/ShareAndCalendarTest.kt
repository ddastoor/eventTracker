package io.github.ddastoor.eventtracker.integrations

import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import androidx.core.content.pm.ShortcutManagerCompat
import io.github.ddastoor.eventtracker.data.Event
import io.github.ddastoor.eventtracker.data.EventType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ShareAndCalendarTest {
    private val day = 86_400L
    private val now = 1_750_000_000L

    @Test
    fun `ShareHelper returns null for null or non-SEND intents and empty SEND intents`() {
        assertNull(ShareHelper.parse(null))
        assertNull(ShareHelper.parse(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))))
        assertNull(ShareHelper.parse(Intent(Intent.ACTION_SEND).apply { type = "text/plain" }))
        assertNull(
            ShareHelper.parse(
                Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, "   ")
                    putExtra(Intent.EXTRA_SUBJECT, "  ")
                },
            ),
        )
    }

    @Test
    fun `ShareHelper parses plain text, subject, stream URI, and Direct Share shortcut id`() {
        val uri = Uri.parse("content://example.provider/receipt.pdf")
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_SUBJECT, "Receipt #42")
            putExtra(Intent.EXTRA_TEXT, "Paid at Auto Shop")
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(ShortcutManagerCompat.EXTRA_SHORTCUT_ID, "${ShortcutsManager.SHORTCUT_PREFIX}oil")
        }

        val share = ShareHelper.parse(intent)
        assertNotNull(share)
        share!!
        assertEquals("Paid at Auto Shop", share.text)
        assertEquals("Receipt #42", share.subject)
        assertEquals(uri, share.streamUri)
        assertEquals("application/pdf", share.mimeType)
        assertEquals("oil", share.shortcutTypeId)
        assertEquals("Receipt #42\nPaid at Auto Shop", ShareHelper.buildInitialNote(share))
    }

    @Test
    fun `ShareHelper ignores non-preset shortcut ids and deduplicates subject in buildInitialNote`() {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Invoice 101")
            putExtra(Intent.EXTRA_TEXT, "invoice 101 - paid in full")
            putExtra(ShortcutManagerCompat.EXTRA_SHORTCUT_ID, "other_shortcut")
        }

        val share = ShareHelper.parse(intent)!!
        assertNull(share.shortcutTypeId)
        assertEquals("invoice 101 - paid in full", ShareHelper.buildInitialNote(share))

        val subjectOnly = ShareHelper.IncomingShare(
            text = null,
            subject = "Only subject",
            streamUri = null,
            mimeType = "text/plain",
            shortcutTypeId = null,
        )
        assertEquals("Only subject", ShareHelper.buildInitialNote(subjectOnly))

        val textOnly = ShareHelper.IncomingShare(
            text = "Only body",
            subject = null,
            streamUri = null,
            mimeType = "text/plain",
            shortcutTypeId = null,
        )
        assertEquals("Only body", ShareHelper.buildInitialNote(textOnly))
    }

    @Test
    fun `CalendarHelper builds ACTION_INSERT intent with predicted times, title, and description`() {
        val type = EventType(id = "oil", name = "Oil change", reminderDays = 90)
        val events = listOf(Event("e1", timestamp = now - 20 * day, typeId = "oil"))

        val intent = CalendarHelper.buildScheduleNextIntent(
            type = type,
            events = events,
            nowEpochSeconds = now,
            extraNote = "Use 5W-30 synthetic",
        )

        val expectedBeginMillis = (now + 70 * day) * 1000L
        assertEquals(Intent.ACTION_INSERT, intent.action)
        assertEquals(CalendarContract.Events.CONTENT_URI, intent.data)
        assertEquals("Oil change", intent.getStringExtra(CalendarContract.Events.TITLE))
        assertEquals(expectedBeginMillis, intent.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, -1L))
        assertEquals(expectedBeginMillis + 3_600_000L, intent.getLongExtra(CalendarContract.EXTRA_EVENT_END_TIME, -1L))
        val description = intent.getStringExtra(CalendarContract.Events.DESCRIPTION).orEmpty()
        assertTrue(description.contains("Use 5W-30 synthetic"))
        assertTrue(description.contains("Custom interval: every 90 days"))
    }

    @Test
    fun `CalendarHelper isFutureEvent respects 60 second threshold`() {
        assertTrue(CalendarHelper.isFutureEvent(now + 2 * day, now))
        assertTrue(CalendarHelper.isFutureEvent(now + 120L, now))
        assertTrue(CalendarHelper.isFutureEvent(now + CalendarHelper.FUTURE_THRESHOLD_SECONDS + 1L, now))
        assertFalse(CalendarHelper.isFutureEvent(now + CalendarHelper.FUTURE_THRESHOLD_SECONDS, now))
        assertFalse(CalendarHelper.isFutureEvent(now + 30L, now))
        assertFalse(CalendarHelper.isFutureEvent(now, now))
        assertFalse(CalendarHelper.isFutureEvent(now - day, now))
    }

    @Test
    fun `CalendarHelper buildAddEventIntent populates exact event timestamp, title, and note`() {
        val type = EventType(id = "dentist", name = "Dentist")
        val futureTime = now + 3 * day
        val eventWithNote = Event(
            id = "e_future_1",
            timestamp = futureTime,
            typeId = "dentist",
            note = "  Bring X-rays  ",
        )

        val intent = CalendarHelper.buildAddEventIntent(type, eventWithNote)
        assertEquals(Intent.ACTION_INSERT, intent.action)
        assertEquals(CalendarContract.Events.CONTENT_URI, intent.data)
        assertEquals("Dentist", intent.getStringExtra(CalendarContract.Events.TITLE))
        assertEquals("Bring X-rays", intent.getStringExtra(CalendarContract.Events.DESCRIPTION))
        assertEquals(futureTime * 1000L, intent.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, -1L))
        assertEquals((futureTime + 3600L) * 1000L, intent.getLongExtra(CalendarContract.EXTRA_EVENT_END_TIME, -1L))

        val eventWithoutNote = Event(
            id = "e_future_2",
            timestamp = futureTime,
            typeId = "dentist",
            note = "   ",
        )
        val fallbackIntent = CalendarHelper.buildAddEventIntent(type, eventWithoutNote)
        assertEquals("Logged in Event Tracker", fallbackIntent.getStringExtra(CalendarContract.Events.DESCRIPTION))
    }

    @Test
    fun `CalendarHelper buildExpiryReminderIntent returns null without expiry and all-day intent when set`() {
        val type = EventType(id = "ins", name = "Car insurance")
        val withoutExpiry = Event(id = "e1", timestamp = now, typeId = "ins", note = "No expiry")
        assertNull(CalendarHelper.buildExpiryReminderIntent(type, withoutExpiry))

        val expiryTs = now + 10 * day
        val withExpiry = Event(
            id = "e2",
            timestamp = now - 355 * day,
            typeId = "ins",
            note = "Policy #9988",
            expiresAt = expiryTs,
        )
        val intent = CalendarHelper.buildExpiryReminderIntent(type, withExpiry)
        assertNotNull(intent)
        intent!!
        assertEquals(Intent.ACTION_INSERT, intent.action)
        assertEquals(CalendarContract.Events.CONTENT_URI, intent.data)
        assertEquals("Car insurance expires", intent.getStringExtra(CalendarContract.Events.TITLE))
        assertEquals("Policy #9988", intent.getStringExtra(CalendarContract.Events.DESCRIPTION))
        assertEquals(expiryTs * 1000L, intent.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, -1L))
        assertEquals((expiryTs + 3600L) * 1000L, intent.getLongExtra(CalendarContract.EXTRA_EVENT_END_TIME, -1L))
        assertTrue(intent.getBooleanExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, false))
    }

    @Test
    fun `CalendarHelper openAddEvent prefers Google Calendar when installed and falls back generically otherwise`() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val shadowApp = org.robolectric.Shadows.shadowOf(app)
        while (shadowApp.nextStartedActivity != null) { /* drain */ }

        val type = EventType(id = "dentist", name = "Dentist")
        val futureTime = now + 2 * day
        val event = Event(id = "e_pref", timestamp = futureTime, typeId = "dentist", note = "Checkup")

        // 1. Without Google Calendar registered, falls back to generic ACTION_INSERT (no package set)
        assertTrue(CalendarHelper.openAddEvent(app, type, event))
        val fallback = shadowApp.nextStartedActivity
        assertNotNull(fallback)
        assertEquals(Intent.ACTION_INSERT, fallback!!.action)
        assertEquals(CalendarContract.Events.CONTENT_URI, fallback.data)
        assertNull(fallback.`package`)
        assertEquals("Dentist", fallback.getStringExtra(CalendarContract.Events.TITLE))

        // 2. When Google Calendar handles ACTION_INSERT, targets com.google.android.calendar directly
        val shadowPm = org.robolectric.Shadows.shadowOf(app.packageManager)
        val googleComponent = android.content.ComponentName(
            CalendarHelper.GOOGLE_CALENDAR_PACKAGE,
            "com.android.calendar.EditEventActivity",
        )
        shadowPm.addActivityIfNotPresent(googleComponent)
        shadowPm.addIntentFilterForActivity(
            googleComponent,
            android.content.IntentFilter(Intent.ACTION_INSERT).apply {
                addCategory(Intent.CATEGORY_DEFAULT)
                addDataScheme("content")
                addDataAuthority(CalendarContract.AUTHORITY, null)
                addDataPath("/events", android.os.PatternMatcher.PATTERN_PREFIX)
            },
        )

        assertTrue(CalendarHelper.openAddEvent(app, type, event))
        val googleLaunched = shadowApp.nextStartedActivity
        assertNotNull(googleLaunched)
        assertEquals(Intent.ACTION_INSERT, googleLaunched!!.action)
        assertEquals(CalendarContract.Events.CONTENT_URI, googleLaunched.data)
        assertEquals(CalendarHelper.GOOGLE_CALENDAR_PACKAGE, googleLaunched.`package`)
        assertEquals("Dentist", googleLaunched.getStringExtra(CalendarContract.Events.TITLE))
        assertEquals("Checkup", googleLaunched.getStringExtra(CalendarContract.Events.DESCRIPTION))
        assertEquals(futureTime * 1000L, googleLaunched.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, -1L))
        assertEquals((futureTime + 3600L) * 1000L, googleLaunched.getLongExtra(CalendarContract.EXTRA_EVENT_END_TIME, -1L))
    }

    @Test
    fun `CalendarHelper buildViewEventIntent and openViewEvent open linked event URI with begin and end extras`() {
        val startEpoch = now + 2 * day
        val defaultIntent = CalendarHelper.buildViewEventIntent(
            calendarEventId = 4242L,
            startEpochSeconds = startEpoch,
        )
        assertEquals(Intent.ACTION_VIEW, defaultIntent.action)
        assertEquals(
            android.content.ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, 4242L),
            defaultIntent.data,
        )
        assertEquals(startEpoch * 1000L, defaultIntent.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, -1L))
        assertEquals((startEpoch + 3600L) * 1000L, defaultIntent.getLongExtra(CalendarContract.EXTRA_EVENT_END_TIME, -1L))

        val customEndIntent = CalendarHelper.buildViewEventIntent(
            calendarEventId = 4242L,
            startEpochSeconds = startEpoch,
            endEpochSeconds = startEpoch + 1800L,
        )
        assertEquals((startEpoch + 1800L) * 1000L, customEndIntent.getLongExtra(CalendarContract.EXTRA_EVENT_END_TIME, -1L))

        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val shadowApp = org.robolectric.Shadows.shadowOf(app)
        while (shadowApp.nextStartedActivity != null) { /* drain */ }

        assertTrue(CalendarHelper.openViewEvent(app, 4242L, startEpoch))
        val launched = shadowApp.nextStartedActivity
        assertNotNull(launched)
        assertEquals(Intent.ACTION_VIEW, launched!!.action)
        assertEquals(
            android.content.ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, 4242L),
            launched.data,
        )
        assertEquals(startEpoch * 1000L, launched.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, -1L))
        assertEquals((startEpoch + 3600L) * 1000L, launched.getLongExtra(CalendarContract.EXTRA_EVENT_END_TIME, -1L))
    }
}
