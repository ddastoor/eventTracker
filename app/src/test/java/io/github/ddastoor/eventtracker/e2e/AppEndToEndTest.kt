package io.github.ddastoor.eventtracker.e2e

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.core.content.pm.ShortcutManagerCompat
import io.github.ddastoor.eventtracker.AppContainer
import io.github.ddastoor.eventtracker.BuildConfig
import io.github.ddastoor.eventtracker.EventTrackerApp
import io.github.ddastoor.eventtracker.R
import io.github.ddastoor.eventtracker.data.Attachment
import io.github.ddastoor.eventtracker.data.Event
import io.github.ddastoor.eventtracker.data.EventType
import io.github.ddastoor.eventtracker.data.FakeGoogle
import io.github.ddastoor.eventtracker.data.GoogleApi
import io.github.ddastoor.eventtracker.data.Op
import io.github.ddastoor.eventtracker.data.SheetSchema
import io.github.ddastoor.eventtracker.data.SheetsBackend
import io.github.ddastoor.eventtracker.data.nowEpochSeconds
import io.github.ddastoor.eventtracker.integrations.QuickLogSheet
import io.github.ddastoor.eventtracker.integrations.ShortcutsManager
import io.github.ddastoor.eventtracker.reminders.FutureEventAlertReceiver
import io.github.ddastoor.eventtracker.reminders.LogEventActionReceiver
import io.github.ddastoor.eventtracker.reminders.ReminderNotifications
import io.github.ddastoor.eventtracker.ui.AppRoot
import io.github.ddastoor.eventtracker.ui.AppViewModel
import io.github.ddastoor.eventtracker.ui.EventTrackerTheme
import io.github.ddastoor.eventtracker.widgets.QuickLogWidgetProvider
import io.github.ddastoor.eventtracker.widgets.StatusWidgetProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs

class E2eTestApp : EventTrackerApp() {
    lateinit var google: FakeGoogle
        private set
    lateinit var sheetsBackend: SheetsBackend
        private set

    override fun createContainer(): AppContainer {
        getSharedPreferences("eventtracker", Context.MODE_PRIVATE)
            .edit()
            .putString("account", "e2e@gmail.com")
            .commit()
        val c = AppContainer(this, connectToGoogle = false)
        google = FakeGoogle()
        sheetsBackend = SheetsBackend(google)
        c.repository.backend = sheetsBackend
        return c
    }

    fun mainSpreadsheetId(): String =
        google.files.values.single { it.props[GoogleApi.APP_KEY] == "data" }.id
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h915dp-xxhdpi", application = E2eTestApp::class)
class AppEndToEndTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var app: E2eTestApp
    private lateinit var vm: AppViewModel
    private lateinit var incomingIntents: MutableStateFlow<Intent?>

    private val day = 86_400L

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication() as E2eTestApp
        incomingIntents = MutableStateFlow(null)
    }

    private fun seedAndSync(types: List<EventType>, events: List<Event> = emptyList()) {
        runBlocking {
            types.forEach { app.container.repository.submit(Op.UpsertType(it)) }
            events.forEach { app.container.repository.submit(Op.UpsertEvent(it)) }
            app.container.repository.syncNow()
        }
        awaitCondition {
            val snap = app.container.repository.snapshot.value
            snap.types.size == types.size && snap.events.size == events.size
        }
    }

    private fun launchAppRoot() {
        vm = AppViewModel(app)
        compose.setContent {
            EventTrackerTheme {
                AppRoot(
                    vm = vm,
                    incomingIntents = incomingIntents,
                    onIntentConsumed = { incomingIntents.value = null },
                )
            }
        }
        compose.waitForIdle()
    }

    private fun awaitCondition(timeoutMs: Long = 5_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(15)
        }
        assertTrue("Condition timed out after ${timeoutMs}ms", predicate())
    }

    @Test
    fun journey1_quickAdd_undo_andSheetsSync() {
        val haircut = EventType("haircut", "Haircut", 0xFF1E5AA8, "✂️", isPreset = true, createdAt = 100)
        seedAndSync(types = listOf(haircut))
        launchAppRoot()

        // Tap preset on Home -> verify Undo snackbar appears and event exists locally
        compose.onAllNodesWithText("Haircut").onFirst().performClick()
        compose.waitUntil(5_000) { app.container.repository.snapshot.value.events.size == 1 }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Undo").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Undo").assertIsDisplayed()

        // Tap Undo -> verify event deleted
        compose.onNodeWithText("Undo").performClick()
        compose.waitUntil(5_000) { app.container.repository.snapshot.value.events.isEmpty() }

        // Tap preset again -> sync -> verify row written to FakeGoogle Events sheet
        compose.onAllNodesWithText("Haircut").onFirst().performClick()
        compose.waitUntil(5_000) { app.container.repository.snapshot.value.events.size == 1 }
        val loggedEvent = app.container.repository.snapshot.value.events.single()

        runBlocking { app.container.repository.syncNow() }
        val eventRows = app.google.dump(app.mainSpreadsheetId(), SheetSchema.EVENTS_SHEET).drop(1)
        assertEquals(1, eventRows.size)
        assertEquals(loggedEvent.id, eventRows[0][0])
        assertEquals("haircut", eventRows[0][2])
    }

    @Test
    fun journey2_typeTemplateAndReminder_quickTimeAndCopyLastNote_syncsEightColSchema() {
        val oil = EventType("oil", "Oil change", 0xFFE08A1E, "🚗", isPreset = true, createdAt = 100)
        seedAndSync(types = listOf(oil))
        launchAppRoot()

        // Go to Types tab and edit Oil change to set reminderDays = 90 and noteTemplate
        compose.onNodeWithText("Types").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Oil change").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Reminder interval (days)").performScrollTo().performTextInput("90")
        compose.onNodeWithText("Default note template").performScrollTo().performTextInput("Odometer:\nCost:")
        compose.onNodeWithText("Save").performClick()
        compose.waitUntil(5_000) {
            val t = app.container.repository.snapshot.value.type("oil")
            t?.reminderDays == 90 && t.noteTemplate == "Odometer:\nCost:"
        }

        // Open EventEditor from Home FAB -> select Oil change -> verify template auto-filled
        compose.onNodeWithText("Quick add").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("New event").performClick()
        compose.waitForIdle()

        // Only 1 type exists so EventEditor auto-selects it and auto-fills the template
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Odometer:\nCost:", substring = true).fetchSemanticsNodes().isNotEmpty()
        }

        // Update note with actual values and pick "Yesterday" quick time chip
        val noteField = compose.onNode(hasSetTextAction() and hasText("Odometer:\nCost:", substring = true))
        noteField.performScrollTo()
        noteField.performTextReplacement("Odometer: 42000\nCost: 85")

        val beforeClickNow = nowEpochSeconds()
        compose.onNodeWithText("Yesterday").performScrollTo().performClick()
        compose.onNodeWithText("Save").performClick()

        compose.waitUntil(5_000) { app.container.repository.snapshot.value.events.size == 1 }
        val savedEvent = app.container.repository.snapshot.value.events.single()
        assertEquals("Odometer: 42000\nCost: 85", savedEvent.note)
        assertTrue(
            "Expected yesterday timestamp within 120s of now-86400",
            abs((beforeClickNow - day) - savedEvent.timestamp) < 120,
        )

        // Open a new EventEditor -> verify "Copy last note" chip copies previous event's note
        compose.onNodeWithContentDescription("New event").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Copy last note").performScrollTo().assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNode(hasSetTextAction() and hasText("Odometer: 42000\nCost: 85", substring = true))
            .assertIsDisplayed()
        compose.onNodeWithContentDescription("Cancel").performClick()
        compose.waitForIdle()

        // Sync and verify expanded EventTypes & Events rows in FakeGoogle
        runBlocking { app.container.repository.syncNow() }
        val mainId = app.mainSpreadsheetId()
        val typesTable = app.google.dump(mainId, SheetSchema.TYPES_SHEET)
        assertEquals(SheetSchema.TYPE_HEADERS, typesTable[0])
        assertEquals(SheetSchema.TYPE_HEADERS.size, typesTable[1].size)
        assertEquals("90", typesTable[1][6])
        assertEquals("Odometer:\nCost:", typesTable[1][7])

        val eventsTable = app.google.dump(mainId, SheetSchema.EVENTS_SHEET)
        assertEquals(2, eventsTable.size) // header + 1 event
        assertEquals("Odometer: 42000\nCost: 85", eventsTable[1][3])
    }

    @Test
    fun journey3_eventsScreen_searchFiltersSmartLinksCalendarAndNavigation() {
        val now = nowEpochSeconds()
        val types = listOf(
            EventType("oil", "Oil change", 0xFFE08A1E, "🚗", true, 100, reminderDays = 90),
            EventType("haircut", "Haircut", 0xFF1E5AA8, "✂️", true, 100),
            EventType("dentist", "Dentist", 0xFF7B4FC9, "🦷", true, 100),
        )
        val events = listOf(
            Event(
                id = "e1",
                timestamp = now - 1 * day,
                typeId = "oil",
                note = "Shop https://maps.app.goo.gl/shop1 call +91 98765 43210",
                attachment = Attachment("file1234567890", "oil-receipt.pdf", "application/pdf"),
            ),
            Event(id = "e2", timestamp = now - 5 * day, typeId = "haircut", note = "Fade with Sam"),
            Event(id = "e3", timestamp = now - 60 * day, typeId = "dentist", note = "Routine checkup"),
        )
        seedAndSync(types, events)
        launchAppRoot()

        compose.onNodeWithText("Events").performClick()
        compose.waitForIdle()

        // Initial total is 3, newest event selected with SmartNoteText & Calendar button
        compose.onNodeWithText("1 / 3").assertIsDisplayed()
        assertTrue(
            compose.onAllNodesWithText("https://maps.app.goo.gl/shop1", substring = true)
                .fetchSemanticsNodes().isNotEmpty(),
        )
        compose.onAllNodesWithText("https://maps.app.goo.gl/shop1", substring = true)
            .onFirst()
            .assertIsDisplayed()
        compose.onNodeWithContentDescription("Schedule next in Google Calendar").assertIsDisplayed()

        // Prev / Next navigation regression
        compose.onNodeWithContentDescription("Next (older) event").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("2 / 3").assertIsDisplayed()
        compose.onNodeWithContentDescription("Previous (newer) event").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("1 / 3").assertIsDisplayed()

        // Filter: 30 days -> excludes 60d-old dentist event
        compose.onNodeWithText("30 days").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("1 / 2").assertIsDisplayed()

        // Filter: Has attachment -> only Oil change remains
        compose.onNodeWithText("Has attachment").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("1 / 1").assertIsDisplayed()

        // Reset quick filters
        compose.onNodeWithText("Has attachment").performClick()
        compose.onNodeWithText("All time").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("1 / 3").assertIsDisplayed()

        // Search by note
        compose.onNode(hasSetTextAction()).performTextInput("Sam")
        compose.waitForIdle()
        compose.onNodeWithText("1 / 1").assertIsDisplayed()

        // Search by attachment filename
        compose.onNodeWithContentDescription("Clear search").performClick()
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).performTextInput("oil-receipt")
        compose.waitForIdle()
        compose.onNodeWithText("1 / 1").assertIsDisplayed()
    }

    @Test
    fun journey4_shareSheetIntent_opensPrefilledEditor_andSavesToRepositoryAndSheets() {
        val types = listOf(
            EventType("haircut", "Haircut", 0xFF1E5AA8, "✂️", true, 100),
            EventType("oil", "Oil change", 0xFFE08A1E, "🚗", true, 100),
        )
        seedAndSync(types)
        launchAppRoot()

        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Garage Invoice")
            putExtra(Intent.EXTRA_TEXT, "Paid $85 for synthetic oil")
            putExtra(ShortcutManagerCompat.EXTRA_SHORTCUT_ID, "${ShortcutsManager.SHORTCUT_PREFIX}oil")
        }
        incomingIntents.value = shareIntent

        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("New event").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasSetTextAction() and hasText("Garage Invoice\nPaid $85 for synthetic oil"))
            .assertIsDisplayed()

        compose.onNodeWithText("Save").performClick()
        compose.waitUntil(5_000) { app.container.repository.snapshot.value.events.size == 1 }
        val saved = app.container.repository.snapshot.value.events.single()
        assertEquals("oil", saved.typeId)
        assertEquals("Garage Invoice\nPaid $85 for synthetic oil", saved.note)

        runBlocking { app.container.repository.syncNow() }
        val rows = app.google.dump(app.mainSpreadsheetId(), SheetSchema.EVENTS_SHEET).drop(1)
        assertEquals(1, rows.size)
        assertEquals("oil", rows[0][2])
        assertEquals("Garage Invoice\nPaid $85 for synthetic oil", rows[0][3])
    }

    @Test
    fun journey5_deepLinkQuickLogAndEditMode() {
        val haircut = EventType(
            id = "haircut",
            name = "Haircut",
            color = 0xFF1E5AA8,
            emoji = "✂️",
            isPreset = true,
            createdAt = 100,
            noteTemplate = "Stylist:",
        )
        seedAndSync(types = listOf(haircut))
        launchAppRoot()

        // 1. Immediate quick-log deep link
        incomingIntents.value = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("eventtracker://log?type=Haircut&note=NFC+tap"),
        )
        compose.waitUntil(5_000) { app.container.repository.snapshot.value.events.size == 1 }
        assertEquals("NFC tap", app.container.repository.snapshot.value.events.single().note)
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Undo").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Undo").assertIsDisplayed()

        // 2. Edit-mode deep link opens EventEditor pre-populated with type's noteTemplate
        incomingIntents.value = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("eventtracker://log?type=Haircut&edit=true"),
        )
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("New event").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasSetTextAction() and hasText("Stylist:")).assertIsDisplayed()
    }

    @Test
    fun journey6_backgroundReceiver_widgets_andQuickLogSheet() {
        val now = nowEpochSeconds()
        val haircut = EventType("haircut", "Haircut", 0xFF1E5AA8, "✂️", true, 100, reminderDays = 30)
        val oil = EventType("oil", "Oil change", 0xFFE08A1E, "🚗", true, 100, reminderDays = 30)
        seedAndSync(
            types = listOf(haircut, oil),
            events = listOf(Event("old1", now - 40 * day, "haircut")),
        )

        // 1. LogEventActionReceiver: ACTION_LOG_EVENT then ACTION_UNDO_EVENT
        val receiver = LogEventActionReceiver()
        receiver.onReceive(
            app,
            Intent(LogEventActionReceiver.ACTION_LOG_EVENT).apply {
                putExtra(LogEventActionReceiver.EXTRA_TYPE_ID, "haircut")
                putExtra(LogEventActionReceiver.EXTRA_NOTE, "From widget")
            },
        )
        awaitCondition { app.container.repository.snapshot.value.events.size == 2 }
        val added = app.container.repository.snapshot.value.events.single { it.note == "From widget" }

        receiver.onReceive(
            app,
            Intent(LogEventActionReceiver.ACTION_UNDO_EVENT).apply {
                putExtra(LogEventActionReceiver.EXTRA_EVENT_ID, added.id)
            },
        )
        awaitCondition { app.container.repository.snapshot.value.events.size == 1 }
        assertFalse(app.container.repository.snapshot.value.events.any { it.id == added.id })

        // 2. QuickLogWidgetProvider & StatusWidgetProvider build RemoteViews cleanly
        val manager = AppWidgetManager.getInstance(app)
        val shadowManager = Shadows.shadowOf(manager)
        val quickWidgetId = shadowManager.createWidget(QuickLogWidgetProvider::class.java, R.layout.widget_quick_log)
        val statusWidgetId = shadowManager.createWidget(StatusWidgetProvider::class.java, R.layout.widget_status)
        QuickLogWidgetProvider().onUpdate(app, manager, intArrayOf(quickWidgetId))
        StatusWidgetProvider().onUpdate(app, manager, intArrayOf(statusWidgetId))
        assertNotNull(shadowManager.getViewFor(quickWidgetId))
        assertNotNull(shadowManager.getViewFor(statusWidgetId))

        // 3. Render QuickLogSheet (QuickLogActivity content) and tap a preset to log
        compose.setContent {
            EventTrackerTheme {
                val snap by app.container.repository.snapshot.collectAsState()
                QuickLogSheet(
                    presets = snap.types.filter { it.isPreset },
                    onLog = { app.container.quickLogType(it.id) },
                    onOpenApp = {},
                    onDismiss = {},
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Quick log").assertIsDisplayed()
        compose.onNodeWithText("v${BuildConfig.VERSION_NAME}").assertIsDisplayed()
        compose.onNodeWithText("Oil change").performClick()
        compose.waitUntil(5_000) {
            app.container.repository.snapshot.value.events.any { it.typeId == "oil" }
        }
    }

    @Test
    fun journey7_settingsRemindersToggle_homeDueBadges_andAllTabsRegression() {
        val now = nowEpochSeconds()
        val haircut = EventType("haircut", "Haircut", 0xFF1E5AA8, "✂️", true, 100, reminderDays = 30)
        val oil = EventType("oil", "Oil change", 0xFFE08A1E, "🚗", true, 100, reminderDays = 30)
        val events = listOf(
            Event("h1", now - 35 * day, "haircut"), // 5 days overdue
            Event("o1", now - 28 * day, "oil"), // due in 2 days
        )
        seedAndSync(listOf(haircut, oil), events)
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        launchAppRoot()

        // Home screen displays Overdue and Due Soon badges
        compose.onNodeWithText("Overdue 5d").assertIsDisplayed()
        compose.onNodeWithText("Due in 2d").assertIsDisplayed()

        // Open Settings and toggle Due & overdue reminders
        assertFalse(app.container.remindersEnabled.value)
        compose.onNodeWithContentDescription("Settings").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Due & overdue reminders").performScrollTo().assertIsDisplayed()
        val remindersSwitch = isToggleable() and hasContentDescription("Due & overdue reminders")
        compose.onNode(remindersSwitch).performScrollTo().performClick()
        compose.waitForIdle()
        assertTrue(app.container.remindersEnabled.value)

        compose.onNode(remindersSwitch).performClick()
        compose.waitForIdle()
        assertFalse(app.container.remindersEnabled.value)

        compose.onNodeWithText("Close").performClick()
        compose.waitForIdle()

        // Navigate across all 4 tabs without crashes or regressions
        compose.onNodeWithText("Events").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("1 / 2").assertIsDisplayed()

        compose.onNodeWithText("Charts").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Types").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Event types").assertIsDisplayed()

        compose.onNodeWithText("Quick add").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Overdue 5d").assertIsDisplayed()
    }

    @Test
    fun journey8_versionBadgeDisplayedOnHomeSettingsAndSignIn() {
        val versionBadge = "v${BuildConfig.VERSION_NAME}"
        val haircut = EventType("haircut", "Haircut", 0xFF1E5AA8, "✂️", true, 100)
        seedAndSync(types = listOf(haircut))
        launchAppRoot()

        // HomeScreen TopAppBar displays both title and synced version badge
        compose.onNodeWithText("Event Tracker").assertIsDisplayed()
        compose.onNodeWithText(versionBadge).assertIsDisplayed()

        // Settings dialog displays exact same BuildConfig.VERSION_NAME
        compose.onNodeWithContentDescription("Settings").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Version ${BuildConfig.VERSION_NAME}").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Close").performClick()
        compose.waitForIdle()

        // Sign out -> SignInScreen displays both Event Tracker heading and synced version badge
        vm.signOut()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Sign in with Google").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Event Tracker").assertIsDisplayed()
        compose.onNodeWithText(versionBadge).assertIsDisplayed()
    }

    @Test
    fun journey9_futureEventOffersCalendarOptionAndSnackbar() {
        val now = nowEpochSeconds()
        val futureTimestamp = now + 2 * day
        val dentist = EventType("dentist", "Dentist", 0xFF7B4FC9, "🦷", true, 100)
        val haircut = EventType("haircut", "Haircut", 0xFF1E5AA8, "✂️", true, 100)
        val futureEvent = Event("e_future", timestamp = futureTimestamp, typeId = "dentist", note = "Teeth cleaning")
        val pastEvent = Event("e_past", timestamp = now - 2 * day, typeId = "haircut", note = "Quick trim")
        seedAndSync(listOf(dentist, haircut), listOf(futureEvent, pastEvent))
        launchAppRoot()

        // 1. EventsScreen DetailPane shows "Add event to Google Calendar" for future event and
        //    "Schedule next in Google Calendar" for past event.
        compose.onNodeWithText("Events").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("1 / 2").assertIsDisplayed()
        compose.onNodeWithContentDescription("Add event to Google Calendar").assertIsDisplayed()

        compose.onNodeWithContentDescription("Next (older) event").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("2 / 2").assertIsDisplayed()
        compose.onNodeWithContentDescription("Schedule next in Google Calendar").assertIsDisplayed()

        compose.onNodeWithContentDescription("Previous (newer) event").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("1 / 2").assertIsDisplayed()

        // 2. Open EventEditor for future event -> "Also add to Calendar" is visible;
        //    tapping "Now" quick-time chip makes it disappear.
        compose.onNodeWithContentDescription("Edit event").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Also add to Calendar").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Open Google Calendar after saving").assertIsDisplayed()

        compose.onNodeWithText("Now").performScrollTo().performClick()
        compose.waitForIdle()
        assertTrue(
            "Expected 'Also add to Calendar' to hide after selecting Now",
            compose.onAllNodesWithText("Also add to Calendar").fetchSemanticsNodes().isEmpty(),
        )
        compose.onNodeWithContentDescription("Cancel").performClick()
        compose.waitForIdle()

        // 3. Save future event WITHOUT enabling toggle -> "Add to Calendar" snackbar appears.
        compose.onNodeWithContentDescription("Edit event").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Also add to Calendar").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Save").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Add to Calendar").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Add to Calendar").assertIsDisplayed()

        // 4. Save future event WITH toggle ON -> immediately launches Calendar ACTION_INSERT intent
        //    and does NOT show the redundant "Add to Calendar" snackbar.
        compose.onNodeWithContentDescription("Edit event").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Also add to Calendar").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Save").performClick()
        compose.waitUntil(5_000) { Shadows.shadowOf(app).peekNextStartedActivity() != null }
        compose.waitForIdle()

        val startedIntent = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull("Expected Calendar ACTION_INSERT intent to be launched", startedIntent)
        assertEquals(Intent.ACTION_INSERT, startedIntent!!.action)
        assertEquals(CalendarContract.Events.CONTENT_URI, startedIntent.data)
        assertEquals("Dentist", startedIntent.getStringExtra(CalendarContract.Events.TITLE))
        assertEquals("Teeth cleaning", startedIntent.getStringExtra(CalendarContract.Events.DESCRIPTION))
        assertEquals(futureTimestamp * 1000L, startedIntent.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, -1L))
        assertEquals((futureTimestamp + 3600L) * 1000L, startedIntent.getLongExtra(CalendarContract.EXTRA_EVENT_END_TIME, -1L))
        assertTrue(
            "Expected no redundant 'Add to Calendar' snackbar when toggle was ON",
            compose.onAllNodesWithText("Add to Calendar").fetchSemanticsNodes().isEmpty(),
        )

        // 5. Saving a current/past event does NOT show "Add to Calendar" snackbar.
        compose.onNodeWithContentDescription("Add event").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("Haircut").onLast().performClick()
        compose.waitForIdle()
        assertTrue(
            compose.onAllNodesWithText("Also add to Calendar").fetchSemanticsNodes().isEmpty(),
        )
        compose.onNodeWithText("Save").performClick()
        compose.waitUntil(5_000) { app.container.repository.snapshot.value.events.size == 3 }
        compose.waitForIdle()
        assertTrue(
            "Expected no 'Add to Calendar' snackbar for current/past event",
            compose.onAllNodesWithText("Add to Calendar").fetchSemanticsNodes().isEmpty(),
        )

        // 6. Even with 2-way Calendar sync ON and Calendar permissions granted, saving an UNLINKED
        //    future event with "Also add to Calendar" ON still launches the pre-filled Google Calendar
        //    ACTION_INSERT composer (with exact title, note, begin, and end time) and records it for auto-linking.
        Shadows.shadowOf(app).grantPermissions(
            Manifest.permission.READ_CALENDAR,
            Manifest.permission.WRITE_CALENDAR,
        )
        app.container.setCalendarSyncEnabled(true)
        while (Shadows.shadowOf(app).nextStartedActivity != null) { /* drain prior intents */ }

        compose.onNodeWithContentDescription("Previous (newer) event").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("1 / 3").assertIsDisplayed()

        compose.onNodeWithContentDescription("Edit event").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Also add to Calendar").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Opens Google Calendar (Event or Task) · auto-links for 2-way sync")
            .performScrollTo()
            .assertIsDisplayed()
        compose.onNodeWithText("Also add to Calendar").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Save").performClick()
        compose.waitUntil(5_000) { Shadows.shadowOf(app).peekNextStartedActivity() != null }
        compose.waitForIdle()

        val twoWayComposerIntent = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull("Expected pre-filled Calendar ACTION_INSERT intent even when calendarSyncEnabled=true", twoWayComposerIntent)
        assertEquals(Intent.ACTION_INSERT, twoWayComposerIntent!!.action)
        assertEquals(CalendarContract.Events.CONTENT_URI, twoWayComposerIntent.data)
        assertEquals("Dentist", twoWayComposerIntent.getStringExtra(CalendarContract.Events.TITLE))
        assertEquals("Teeth cleaning", twoWayComposerIntent.getStringExtra(CalendarContract.Events.DESCRIPTION))
        assertEquals(futureTimestamp * 1000L, twoWayComposerIntent.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, -1L))
        assertEquals((futureTimestamp + 3600L) * 1000L, twoWayComposerIntent.getLongExtra(CalendarContract.EXTRA_EVENT_END_TIME, -1L))
        assertTrue(
            "Expected unlinked event id to be queued for Calendar auto-linking",
            "e_future" in app.container.pendingCalendarLinkIds(),
        )
    }

    @Test
    fun journey10_upcomingAndExpiringSections_andFutureExcludedFromCharts() {
        val now = nowEpochSeconds()
        val dentist = EventType("dentist", "Dentist", 0xFF7B4FC9, "🦷", true, 100)
        val insurance = EventType("insurance", "Car insurance", 0xFFD3455B, "🛡️", true, 100)
        val haircut = EventType("haircut", "Haircut", 0xFF1E5AA8, "✂️", true, 100)
        val oil = EventType("oil", "Oil change", 0xFFE08A1E, "🚗", true, 100)

        val futureDentist = Event(
            id = "e_future_dentist",
            timestamp = now + 4 * day,
            typeId = "dentist",
            note = "Dr. Patel follow-up",
        )
        val expiringInsurance = Event(
            id = "e_expiring_ins",
            timestamp = now - 355 * day,
            typeId = "insurance",
            note = "Policy #4421",
            expiresAt = now + 10 * day + 3600L,
        )
        val pastHaircut = Event(
            id = "e_past_haircut",
            timestamp = now - 5 * day,
            typeId = "haircut",
            note = "Trim with Sam",
        )
        val pastOil = Event(
            id = "e_past_oil",
            timestamp = now - 20 * day,
            typeId = "oil",
            note = "5W-30 synthetic",
        )

        seedAndSync(
            types = listOf(dentist, insurance, haircut, oil),
            events = listOf(futureDentist, expiringInsurance, pastHaircut, pastOil),
        )
        launchAppRoot()

        // 1. HomeScreen displays "Upcoming" with future Dentist event and "Expiring soon" with Insurance event
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Upcoming"))
        compose.onNodeWithText("Upcoming").assertIsDisplayed()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Dr. Patel follow-up"))
        compose.onNodeWithText("Dr. Patel follow-up").assertIsDisplayed()

        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Expiring soon"))
        compose.onNodeWithText("Expiring soon").assertIsDisplayed()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Policy #4421"))
        compose.onNodeWithText("Policy #4421").assertIsDisplayed()
        compose.onNodeWithText("Expires in 10d").assertIsDisplayed()

        // "Recent" section is shown with past events and excludes the future Dentist event
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Recent"))
        compose.onNodeWithText("Recent").assertIsDisplayed()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Trim with Sam", substring = true))
        compose.onNodeWithText("Trim with Sam", substring = true).assertIsDisplayed()
        assertEquals(
            "Future Dentist event should appear only in Upcoming, not duplicated in Recent",
            1,
            compose.onAllNodesWithText("Dr. Patel follow-up", substring = true).fetchSemanticsNodes().size,
        )

        // 2. Navigate to Charts tab -> Dentist is the first preset so selected by default;
        //    verify future Dentist event is NOT counted or listed in ChartsScreen.
        compose.onNodeWithText("Charts").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Occurrences (0)").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("No events in this range.").performScrollTo().assertIsDisplayed()
        assertTrue(
            "Future Dentist event must be excluded from ChartsScreen",
            compose.onAllNodesWithText("Dr. Patel follow-up", substring = true).fetchSemanticsNodes().isEmpty(),
        )

        // Switching to Haircut confirms past events still chart normally
        compose.onNodeWithText("Haircut").performScrollTo().performClick()
        compose.onNodeWithText("Dentist").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Occurrences (1)").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Trim with Sam").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun journey11_naturalLanguageQuickEntry_smartDateChip_autoDelta_andExpiry() {
        val now = nowEpochSeconds()
        val oil = EventType("oil", "Oil change", 0xFFE08A1E, "🚗", true, 100, defaultUnit = "km")
        val dentist = EventType("dentist", "Dentist", 0xFF7B4FC9, "🦷", true, 100)
        val earlierOil = Event(
            id = "e_oil_prev",
            timestamp = now - 60 * day,
            typeId = "oil",
            note = "First service",
            numericValue = 42_150.0,
            valueUnit = "km",
        )
        seedAndSync(types = listOf(oil, dentist), events = listOf(earlierOil))
        launchAppRoot()

        // 1. Submit "oil change 47800 km synthetic" in Home's Quick Entry bar -> logs immediately with Undo
        compose.onNode(hasSetTextAction()).performTextInput("oil change 47800 km synthetic")
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Submit quick log").performClick()

        compose.waitUntil(5_000) { app.container.repository.snapshot.value.events.size == 2 }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Undo").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Undo").assertIsDisplayed()

        val loggedOil = app.container.repository.snapshot.value.events.single { it.id != "e_oil_prev" }
        assertEquals("oil", loggedOil.typeId)
        assertEquals(47_800.0, loggedOil.numericValue!!, 1e-6)
        assertEquals("km", loggedOil.valueUnit)
        assertEquals("synthetic", loggedOil.note)

        // Verify value + auto-delta rendered in EventsScreen
        compose.onNodeWithText("Events").performClick()
        compose.waitForIdle()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("47,800 km (+5,650 km)", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onAllNodesWithText("47,800 km (+5,650 km)", substring = true).onFirst().assertIsDisplayed()

        // 2. Submit "dentist tomorrow 11am Dr. Patel" in Home's Quick Entry bar ->
        //    opens EventEditor pre-filled with Dentist, future timestamp, note, and "Also add to Calendar"
        compose.onNodeWithText("Quick add").performClick()
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).performTextInput("dentist tomorrow 11am Dr. Patel")
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Submit quick log").performClick()

        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("New event").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasSetTextAction() and hasText("Dr. Patel")).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Also add to Calendar").performScrollTo().assertIsDisplayed()

        // 3. Smart date chip in EventEditor: type "Appointment on 20 Dec at 4:30 pm" into Note ->
        //    verify "Set to ..." chip appears, tap it to update timestamp, set +1y expiry, and Save
        val noteField = compose.onNode(hasSetTextAction() and hasText("Dr. Patel"))
        noteField.performScrollTo()
        noteField.performTextReplacement("Appointment on 20 Dec at 4:30 pm")
        compose.waitForIdle()

        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Set to ", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Set to ", substring = true).performScrollTo().assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertTrue(
            "Expected smart date chip to disappear once timestamp matches parsed date",
            compose.onAllNodesWithText("Set to ", substring = true).fetchSemanticsNodes().isEmpty(),
        )

        compose.onNodeWithText("+1y").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Save").performClick()

        compose.waitUntil(5_000) { app.container.repository.snapshot.value.events.size == 3 }
        val savedDentist = app.container.repository.snapshot.value.events.single { it.typeId == "dentist" }
        val localDt = Instant.ofEpochSecond(savedDentist.timestamp).atZone(ZoneId.systemDefault()).toLocalDateTime()
        assertEquals(12, localDt.monthValue)
        assertEquals(20, localDt.dayOfMonth)
        assertEquals(16, localDt.hour)
        assertEquals(30, localDt.minute)
        assertEquals(0, localDt.second)
        assertNotNull("Expected expiry timestamp after tapping +1y chip", savedDentist.expiresAt)
    }

    @Test
    fun journey12_cooldownGuard_starredVault_searchBanner_snoozeReceiver_andWorkspaces() {
        val now = nowEpochSeconds()
        val meds = EventType("meds", "Vitamins", 0xFF2E9E6A, "💊", true, 100, cooldownMinutes = 15)
        val oil = EventType("oil", "Oil change", 0xFFE08A1E, "🚗", true, 100, defaultUnit = "km")
        val recentMeds = Event("e_meds_now", timestamp = now - 60L, typeId = "meds", note = "Morning dose")
        val pastOil = Event(
            id = "e_oil_past",
            timestamp = now - 3 * day,
            typeId = "oil",
            note = "Full synthetic",
            numericValue = 45_000.0,
            valueUnit = "km",
        )
        seedAndSync(types = listOf(meds, oil), events = listOf(recentMeds, pastOil))
        launchAppRoot()

        // 1. Cooldown guard: tapping a preset with cooldownMinutes = 15 logged 1m ago shows "Logged recently" dialog
        compose.onAllNodesWithText("Vitamins").onFirst().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Logged recently").assertIsDisplayed()
        compose.onNodeWithText("Log again").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        assertEquals(2, app.container.repository.snapshot.value.events.size)

        // 2. Star an event in EventsScreen and toggle "Starred" filter chip
        compose.onNodeWithText("Events").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("1 / 2").assertIsDisplayed()
        compose.onNodeWithContentDescription("Star for offline vault").performClick()
        compose.waitUntil(5_000) {
            app.container.repository.snapshot.value.events.any { it.isStarred }
        }
        compose.onNodeWithText("Starred").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("1 / 1").assertIsDisplayed()
        // Clear Starred filter before search check
        compose.onNodeWithText("Starred").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("1 / 2").assertIsDisplayed()

        // 3. Click Home's "Search events" icon, then feed eventtracker://search?q=Oil deep link ->
        //    verify instant "Last Oil change: ..." answer banner is displayed
        compose.onNodeWithText("Quick add").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Search events").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("1 / 2").assertIsDisplayed()

        incomingIntents.value = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("eventtracker://search?q=Oil"),
        )
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Last Oil change:", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Last Oil change:", substring = true).assertIsDisplayed()

        // 4. Invoke LogEventActionReceiver with ACTION_SNOOZE_REMINDER -> snoozedUntilDay set to tomorrow
        val expectedTomorrowEpochDay = LocalDate.now().toEpochDay() + 1L
        LogEventActionReceiver().onReceive(
            app,
            Intent(LogEventActionReceiver.ACTION_SNOOZE_REMINDER).apply {
                putExtra(LogEventActionReceiver.EXTRA_TYPE_ID, "oil")
            },
        )
        assertEquals(expectedTomorrowEpochDay, app.container.reminderPrefs.snoozedUntilDay("oil"))

        // 5. Open SettingsDialog -> verify "Optimize photo size" toggle and "Workspaces" section
        compose.onNodeWithContentDescription("Settings").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Optimize photo size").performScrollTo().assertIsDisplayed()
        assertTrue(app.container.compressPhotos.value)
        val photoSwitch = isToggleable() and hasContentDescription("Optimize photo size")
        compose.onNode(photoSwitch).performScrollTo().performClick()
        compose.waitForIdle()
        assertFalse(app.container.compressPhotos.value)
        compose.onNode(photoSwitch).performClick()
        compose.waitForIdle()
        assertTrue(app.container.compressPhotos.value)

        compose.onNodeWithText("Workspaces (Personal / Shared)").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Personal").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("New shared").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Join sheet").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Close").performClick()
    }

    @Test
    fun journey13_twoWayCalendarAndTasksSyncUI_andPostponementReconciliation() {
        val zone = ZoneId.systemDefault()
        val futureDate = LocalDate.now(zone).plusDays(2)
        val postponedDate = futureDate.plusDays(4)
        val initialTs = futureDate.atTime(11, 30, 0).atZone(zone).toEpochSecond()
        val unlinkedTsWithTrailingSeconds = futureDate.atTime(12, 30, 47).atZone(zone).toEpochSecond()
        val expectedZeroedUnlinkedTs = futureDate.atTime(12, 30, 0).atZone(zone).toEpochSecond()
        val expectedPostponedUnlinkedTs = postponedDate.atTime(12, 30, 0).atZone(zone).toEpochSecond()

        val dentist = EventType("dentist", "Dentist", 0xFF7B4FC9, "🦷", true, 100)
        val unlinkedFuture = Event(
            id = "e_future_unlinked",
            timestamp = unlinkedTsWithTrailingSeconds,
            typeId = "dentist",
            note = "Routine cleaning",
        )
        val syncedEvent = Event(
            id = "e_synced_both",
            timestamp = initialTs,
            typeId = "dentist",
            note = "Crown follow-up",
            calendarEventId = 77701L,
            googleTaskId = "gtask_777",
        )
        seedAndSync(types = listOf(dentist), events = listOf(unlinkedFuture, syncedEvent))
        launchAppRoot()

        // 1. Open EventsScreen: first event is unlinkedFuture (with :47 trailing seconds).
        //    Verify "Also add to Google Tasks" is completely removed from EventEditor,
        //    DatePickDialog zeroes :seconds (:47 -> :00), and "Also add to Calendar" hides on "Now".
        compose.onNodeWithText("Events").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("1 / 2").assertIsDisplayed()
        compose.onNodeWithContentDescription("Edit event").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Also add to Calendar").performScrollTo().assertIsDisplayed()
        assertTrue(
            "Also add to Google Tasks toggle must be completely removed from EventEditor",
            compose.onAllNodesWithText("Also add to Google Tasks").fetchSemanticsNodes().isEmpty(),
        )

        // Confirming DatePickDialog zeroes trailing :47 seconds down to :00
        compose.onNodeWithText(io.github.ddastoor.eventtracker.ui.Fmt.date(futureDate))
            .performScrollTo()
            .performClick()
        compose.waitForIdle()
        compose.onNodeWithText("OK").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Save").performClick()
        compose.waitUntil(5_000) {
            app.container.repository.snapshot.value.events.single { it.id == "e_future_unlinked" }.timestamp ==
                expectedZeroedUnlinkedTs
        }
        assertEquals(
            0L,
            app.container.repository.snapshot.value.events.single { it.id == "e_future_unlinked" }.timestamp % 60L,
        )

        // Re-open Editor to verify Calendar toggle hides when switching to "Now"
        compose.onNodeWithContentDescription("Edit event").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Now").performScrollTo().performClick()
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText("Also add to Calendar").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("Also add to Google Tasks").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithContentDescription("Cancel").performClick()
        compose.waitForIdle()

        // 2. Navigate to the linked event -> verify both 2-way synced badges appear in DetailPane
        //    and EventEditor still never renders "Also add to Google Tasks".
        compose.onNodeWithContentDescription("Next (older) event").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("2 / 2").assertIsDisplayed()
        compose.onNodeWithText("Calendar 2-way synced").assertIsDisplayed()
        compose.onNodeWithText("Tasks 2-way synced").assertIsDisplayed()

        compose.onNodeWithContentDescription("Edit event").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Also add to Calendar").performScrollTo().assertIsDisplayed()
        assertTrue(
            "Also add to Google Tasks toggle must not appear on linked events either",
            compose.onAllNodesWithText("Also add to Google Tasks").fetchSemanticsNodes().isEmpty(),
        )
        compose.onNodeWithContentDescription("Cancel").performClick()
        compose.waitForIdle()

        // 3. Open SettingsDialog -> verify both 2-way sync switches, updated honest Tasks subtitle, & Enable Tasks API button.
        compose.onNodeWithContentDescription("Settings").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("2-way Calendar & Tasks sync").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("2-way Google Calendar sync").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("2-way Google Tasks sync").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Auto-links Tasks created via Calendar · syncs date changes (Google API hides times)")
            .performScrollTo()
            .assertIsDisplayed()
        compose.onNodeWithText("Enable Tasks API").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Close").performClick()
        compose.waitForIdle()

        // 4. Real-world Calendar Task tab auto-link + subsequent postponement reconciliation flow:
        //    Enable tasksSyncEnabled -> save unlinkedFuture with "Also add to Calendar" ON ->
        //    launches Google Calendar composer intent & queues pending auto-link ->
        //    user picks Task in Google Calendar (mocked via listTasks returning gtask_from_cal_99) ->
        //    pullExternalScheduleChanges() auto-links googleTaskId = "gtask_from_cal_99" ->
        //    postponement (+4 days) via getTask updates local timestamp (preserving local time) & syncs to Sheets col 13!
        var task99DueIso = "${futureDate}T00:00:00.000Z"
        val mockServer = okhttp3.mockwebserver.MockWebServer().apply {
            dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): okhttp3.mockwebserver.MockResponse {
                    val path = request.requestUrl?.encodedPath.orEmpty()
                    return when {
                        request.method == "GET" && path == "/tasks/v1/lists/@default/tasks" ->
                            okhttp3.mockwebserver.MockResponse().setBody(
                                """{"items":[{"id":"gtask_777","title":"Dentist","due":"${futureDate}T00:00:00.000Z","status":"needsAction"},{"id":"gtask_from_cal_99","title":"Dentist","due":"$task99DueIso","status":"needsAction"}]}""",
                            )
                        request.method == "GET" && path == "/tasks/v1/lists/@default/tasks/gtask_from_cal_99" ->
                            okhttp3.mockwebserver.MockResponse().setBody(
                                """{"id":"gtask_from_cal_99","title":"Dentist","due":"$task99DueIso","status":"needsAction"}""",
                            )
                        request.method == "GET" && path == "/tasks/v1/lists/@default/tasks/gtask_777" ->
                            okhttp3.mockwebserver.MockResponse().setBody(
                                """{"id":"gtask_777","title":"Dentist","notes":"Crown follow-up","due":"${futureDate}T00:00:00.000Z","status":"needsAction"}""",
                            )
                        else -> okhttp3.mockwebserver.MockResponse().setResponseCode(404)
                    }
                }
            }
            start()
        }
        try {
            val baseUrl = mockServer.url("/tasks/v1").toString().trimEnd('/')
            app.container.tasksApi = io.github.ddastoor.eventtracker.data.GoogleTasksApi(
                tokenProvider = { "mock-tasks-token" },
                baseUrl = baseUrl,
            )
            app.container.setTasksSyncEnabled(true)
            while (Shadows.shadowOf(app).nextStartedActivity != null) { /* drain prior intents */ }

            // Edit unlinkedFuture with "Also add to Calendar" toggled ON -> launches Google Calendar composer & queues pending auto-link
            compose.onNodeWithContentDescription("Previous (newer) event").performClick()
            compose.waitForIdle()
            compose.onNodeWithText("1 / 2").assertIsDisplayed()
            compose.onNodeWithContentDescription("Edit event").performClick()
            compose.waitForIdle()
            assertTrue(
                "Also add to Google Tasks toggle must not appear even when tasksSyncEnabled is ON",
                compose.onAllNodesWithText("Also add to Google Tasks").fetchSemanticsNodes().isEmpty(),
            )
            compose.onNodeWithText("Also add to Calendar").performScrollTo().performClick()
            compose.waitForIdle()
            compose.onNodeWithText("Save").performClick()

            compose.waitUntil(5_000) {
                "e_future_unlinked" in app.container.pendingCalendarLinkIds() &&
                    Shadows.shadowOf(app).peekNextStartedActivity() != null
            }
            val calendarComposerIntent = Shadows.shadowOf(app).nextStartedActivity
            assertNotNull("Expected Google Calendar composer ACTION_INSERT intent", calendarComposerIntent)
            assertEquals(Intent.ACTION_INSERT, calendarComposerIntent!!.action)
            assertEquals(CalendarContract.Events.CONTENT_URI, calendarComposerIntent.data)
            assertEquals("Dentist", calendarComposerIntent.getStringExtra(CalendarContract.Events.TITLE))
            assertTrue(
                "Expected e_future_unlinked to be queued for auto-linking",
                "e_future_unlinked" in app.container.pendingCalendarLinkIds(),
            )

            // Pull #1: User chose "Task" in Google Calendar -> listTasks auto-links googleTaskId = "gtask_from_cal_99"
            val autoLinkUpdatedCount = runBlocking {
                app.container.pullExternalScheduleChanges()
            }
            assertEquals(0, autoLinkUpdatedCount)
            compose.waitUntil(5_000) {
                app.container.repository.snapshot.value.events.single { it.id == "e_future_unlinked" }.googleTaskId ==
                    "gtask_from_cal_99"
            }
            assertFalse(
                "Auto-linked task event should be removed from pending links",
                "e_future_unlinked" in app.container.pendingCalendarLinkIds(),
            )
            compose.waitForIdle()
            compose.onNodeWithText("Tasks 2-way synced").assertIsDisplayed()

            // Pull #2: Task postponed by +4 days in Google Tasks -> updates local timestamp (preserving 12:30 time) & syncs to Sheets col 13
            task99DueIso = "${postponedDate}T00:00:00.000Z"
            val updatedCount = runBlocking {
                val count = app.container.pullExternalScheduleChanges()
                app.container.repository.syncNow()
                count
            }
            assertEquals(1, updatedCount)

            val updatedLocal = app.container.repository.snapshot.value.events.single { it.id == "e_future_unlinked" }
            assertEquals(expectedPostponedUnlinkedTs, updatedLocal.timestamp)
            assertEquals("gtask_from_cal_99", updatedLocal.googleTaskId)

            val sheetRows = app.google.dump(app.mainSpreadsheetId(), SheetSchema.EVENTS_SHEET)
            assertEquals(SheetSchema.EVENT_HEADERS, sheetRows.first())
            val autoLinkedRow = sheetRows.drop(1).single { it[0] == "e_future_unlinked" }
            assertEquals(expectedPostponedUnlinkedTs.toString(), autoLinkedRow[1])
            assertEquals("gtask_from_cal_99", autoLinkedRow[13])
        } finally {
            mockServer.shutdown()
        }
    }

    @Test
    fun journey14_notificationPostponeOpensEventEditorAndReschedulesReminder() {
        val zone = ZoneId.systemDefault()
        val now = nowEpochSeconds()
        val expectedNewTimestamp = LocalDate.now(zone).plusDays(1).atTime(15, 30, 0).atZone(zone).toEpochSecond()

        val dentist = EventType("dentist", "Dentist", 0xFF7B4FC9, "🦷", true, 100)
        val haircut = EventType("haircut", "Haircut", 0xFF1E5AA8, "✂️", true, 101)
        val dueNowEvent = Event(
            id = "e_due_now",
            timestamp = now - 60L,
            typeId = "dentist",
            note = "Semi-annual checkup",
        )
        // Newer event ensures Postpone deep link targets e_due_now specifically, not merely the newest event.
        val newerHaircut = Event(
            id = "e_newer_haircut",
            timestamp = now - 10L,
            typeId = "haircut",
            note = "Quick trim",
        )
        seedAndSync(types = listOf(dentist, haircut), events = listOf(dueNowEvent, newerHaircut))
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        launchAppRoot()

        // 1. Trigger FutureEventAlertReceiver so the upcoming notification is posted in ShadowNotificationManager
        FutureEventAlertReceiver().onReceive(
            app,
            Intent(FutureEventAlertReceiver.ACTION_FUTURE_EVENT_ALERT).apply {
                putExtra(FutureEventAlertReceiver.EXTRA_EVENT_ID, "e_due_now")
            },
        )
        val nm = app.getSystemService(NotificationManager::class.java)
        val expectedNotifId = ReminderNotifications.upcomingNotificationId("e_due_now")
        val posted = Shadows.shadowOf(nm).getNotification(expectedNotifId)
        assertNotNull("Expected upcoming alert notification to be posted", posted)
        assertEquals(ReminderNotifications.CHANNEL_UPCOMING, posted!!.channelId)
        assertEquals(listOf("Done", "Snooze 1h", "Postpone"), posted.actions.map { it.title.toString() })

        // 2. Extract the "Postpone" action's exact saved Intent and deliver it into AppRoot
        val postponeAction = posted.actions.single { it.title.toString() == "Postpone" }
        val postponePendingShadow = Shadows.shadowOf(postponeAction.actionIntent)
        assertTrue("Postpone action must launch Activity directly (no trampoline)", postponePendingShadow.isActivity)
        incomingIntents.value = postponePendingShadow.savedIntent

        // 3. Assert notification was dismissed and EventEditor opened immediately for that exact event
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Edit event").fetchSemanticsNodes().isNotEmpty()
        }
        assertNull(
            "Upcoming notification must be cancelled when Postpone opens EventEditor",
            Shadows.shadowOf(nm).getNotification(expectedNotifId),
        )
        compose.onNodeWithText("Edit event").assertIsDisplayed()
        compose.onNode(hasText("Dentist") and isSelected()).assertIsDisplayed()
        val noteField = compose.onNode(hasSetTextAction() and hasText("Semi-annual checkup"))
        noteField.performScrollTo().assertIsDisplayed()

        // 4. Pick a new future date & time via EventEditor's smart "Set to ..." chip and tap Save
        noteField.performTextReplacement("Semi-annual checkup tomorrow at 3:30 pm")
        compose.waitForIdle()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Set to ", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Set to ", substring = true).performScrollTo().assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Save").performClick()

        // 5. Assert repository timestamp updated, confirmation snackbar shown, exact alarm rescheduled, and Sheets synced
        compose.waitUntil(5_000) {
            app.container.repository.snapshot.value.events.firstOrNull { it.id == "e_due_now" }?.timestamp ==
                expectedNewTimestamp
        }
        assertEquals(
            expectedNewTimestamp,
            app.container.repository.snapshot.value.events.single { it.id == "e_due_now" }.timestamp,
        )
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Saved · reminder set for ", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Saved · reminder set for ", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Add to Calendar").assertIsDisplayed()

        val alarmManager = app.getSystemService(AlarmManager::class.java)
        @Suppress("DEPRECATION")
        fun findRescheduledAlarm() = Shadows.shadowOf(alarmManager).scheduledAlarms.firstOrNull { alarm ->
            alarm.triggerAtMs == expectedNewTimestamp * 1000L &&
                alarm.operation?.let { Shadows.shadowOf(it).savedIntent }
                    ?.getStringExtra(FutureEventAlertReceiver.EXTRA_EVENT_ID) == "e_due_now"
        }
        awaitCondition { findRescheduledAlarm() != null }
        val rescheduledAlarm = findRescheduledAlarm()!!
        assertEquals(AlarmManager.RTC_WAKEUP, rescheduledAlarm.getType())
        assertEquals(0L, rescheduledAlarm.windowLengthMs)
        assertTrue(rescheduledAlarm.isAllowWhileIdle)

        runBlocking { app.container.repository.syncNow() }
        val eventRows = app.google.dump(app.mainSpreadsheetId(), SheetSchema.EVENTS_SHEET).drop(1)
        val syncedRow = eventRows.single { it[0] == "e_due_now" }
        assertEquals(expectedNewTimestamp.toString(), syncedRow[1])

        // 6. Verify notification body tap opens the event in EventsScreen (without opening EventEditor)
        //    and an unknown event deep link displays the "Event not found" snackbar.
        compose.onNodeWithText("Quick add").performClick()
        compose.waitForIdle()
        val bodyIntent = Shadows.shadowOf(posted.contentIntent).savedIntent
        incomingIntents.value = bodyIntent
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("1 / 2").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(
            "Notification body tap should view the event without opening EventEditor",
            compose.onAllNodesWithText("Edit event").fetchSemanticsNodes().isEmpty(),
        )
        compose.onAllNodesWithText("Semi-annual checkup", substring = true).onFirst().assertIsDisplayed()

        incomingIntents.value = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("eventtracker://event?id=deleted_event_id&edit=true"),
        )
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Event not found").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Event not found").assertIsDisplayed()
    }
}
