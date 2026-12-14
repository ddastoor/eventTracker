package io.github.ddastoor.eventtracker

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import com.github.takahirom.roborazzi.captureRoboImage
import io.github.ddastoor.eventtracker.data.Attachment
import io.github.ddastoor.eventtracker.data.Event
import io.github.ddastoor.eventtracker.data.EventType
import io.github.ddastoor.eventtracker.data.LocalStore
import io.github.ddastoor.eventtracker.data.Snapshot
import io.github.ddastoor.eventtracker.data.nowEpochSeconds
import io.github.ddastoor.eventtracker.integrations.QuickLogActivity
import io.github.ddastoor.eventtracker.ui.AppRoot
import io.github.ddastoor.eventtracker.ui.AppViewModel
import io.github.ddastoor.eventtracker.ui.EventDraft
import io.github.ddastoor.eventtracker.ui.EventEditor
import io.github.ddastoor.eventtracker.ui.EventTrackerTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Seeded app highlighting overdue/due-soon badges, note templates, smart links, and attachments. */
class NewFeaturesSeededApp : EventTrackerApp() {
    override fun createContainer(): AppContainer {
        seed(this)
        return AppContainer(this, connectToGoogle = false)
    }

    companion object {
        fun seed(ctx: Context) {
            ctx.getSharedPreferences("eventtracker", Context.MODE_PRIVATE)
                .edit()
                .putString("account", "me@gmail.com")
                .commit()
            val now = System.currentTimeMillis() / 1000
            val day = 86_400L
            val types = listOf(
                EventType(
                    id = "haircut",
                    name = "Haircut",
                    color = 0xFF1E5AA8,
                    emoji = "✂️",
                    isPreset = true,
                    createdAt = now - 400 * day,
                    reminderDays = 30,
                    noteTemplate = "Stylist:\nStyle:",
                ),
                EventType(
                    id = "oil",
                    name = "Oil change",
                    color = 0xFFE08A1E,
                    emoji = "🚗",
                    isPreset = true,
                    createdAt = now - 400 * day,
                    reminderDays = 90,
                    noteTemplate = "Odometer:\nCost:\nShop:",
                ),
                EventType(
                    id = "dentist",
                    name = "Dentist",
                    color = 0xFF7B4FC9,
                    emoji = "🦷",
                    isPreset = true,
                    createdAt = now - 400 * day,
                    reminderDays = 180,
                ),
                EventType(
                    id = "gym",
                    name = "Gym",
                    color = 0xFF2E9E6A,
                    emoji = "🏋️",
                    isPreset = true,
                    createdAt = now - 400 * day,
                ),
            )
            val events = listOf(
                Event(
                    id = "e_oil_new",
                    timestamp = now - 2 * 3600L,
                    typeId = "oil",
                    note = "Synthetic 5W-30 at https://maps.app.goo.gl/autoShop · call +91 98765 43210 · receipt@autoshop.example",
                    attachment = Attachment("oilReceiptId123", "oil-service-receipt.png", "image/png"),
                ),
                Event(
                    id = "e_haircut_old",
                    timestamp = now - 36 * day,
                    typeId = "haircut",
                    note = "Fade with Sam at Downtown Barbers",
                ),
                Event(
                    id = "e_dentist_due",
                    timestamp = now - 178 * day,
                    typeId = "dentist",
                    note = "Semi-annual cleaning",
                ),
                Event(
                    id = "e_gym_1",
                    timestamp = now - 6 * day,
                    typeId = "gym",
                    note = "Upper body",
                ),
                Event(
                    id = "e_gym_2",
                    timestamp = now - 2 * day,
                    typeId = "gym",
                    note = "Leg day",
                ),
            )
            LocalStore(File(ctx.filesDir, "data")).saveSnapshot(Snapshot(types, events))
            writeReceipt(File(ctx.cacheDir, "attachments/oilReceiptId123"))
        }

        private fun writeReceipt(file: File) {
            file.parentFile!!.mkdirs()
            val bmp = Bitmap.createBitmap(600, 720, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.drawColor(0xFFFDFBF5.toInt())
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFF222222.toInt()
                textSize = 32f
                typeface = Typeface.MONOSPACE
            }
            val lines = listOf(
                "  AUTO CARE SERVICE", "  -----------------", "",
                "Synthetic 5W-30    65.00", "Oil Filter         15.00", "Inspection          0.00", "",
                "TOTAL             $80.00", "", "Odometer: 42,150 km", "Next due: 90 days",
            )
            lines.forEachIndexed { i, s -> c.drawText(s, 36f, 72f + i * 48f, p) }
            file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}

private const val OUT = "build/screenshots"

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h915dp-xxhdpi", application = NewFeaturesSeededApp::class)
class NewFeaturesScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun newFeatureScreens() {
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("$OUT/home_due_badges.png")

        // EventsScreen with search bar, filter chips, SmartNoteText links, Calendar button, attachment
        compose.onNodeWithText("Events").performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("$OUT/events_search_and_links.png")

        // TypesScreen with Pin icons & interval labels
        compose.onNodeWithText("Types").performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("$OUT/types_with_pin.png")

        // TypeEditor dialog with Reminder interval, Note template, Copy NFC/Deep link
        compose.onNodeWithText("Oil change").performClick()
        compose.waitForIdle()
        compose.onNode(isDialog()).captureRoboImage("$OUT/type_editor_dialog.png")
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()

        // SettingsDialog with Due & overdue reminders switch
        compose.onNodeWithContentDescription("Settings").performClick()
        compose.waitForIdle()
        compose.onNode(isDialog()).captureRoboImage("$OUT/settings_reminders.png")
        compose.onNodeWithText("Close").performClick()
        compose.waitForIdle()

        // EventEditor with Quick Time chips, Copy last note, Voice mic, Scan document + Attach file + Take photo
        compose.onNodeWithText("Quick add").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("New event").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("Haircut").onLast().performClick()
        compose.waitForIdle()
        compose.onNode(isDialog()).captureRoboImage("$OUT/event_editor_productivity.png")
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h915dp-xxhdpi", application = NewFeaturesSeededApp::class)
class FutureEventCalendarScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun futureEventEditorWithCalendarToggleOn() {
        val app = RuntimeEnvironment.getApplication() as NewFeaturesSeededApp
        val vm = AppViewModel(app)
        val snap = app.container.repository.snapshot.value
        val futureDraft = EventDraft(
            id = null,
            typeId = "dentist",
            timestamp = nowEpochSeconds() + 3 * 86_400L,
            note = "Semi-annual cleaning at Dr. Patel",
            attachment = null,
        )
        compose.setContent {
            EventTrackerTheme {
                EventEditor(
                    vm = vm,
                    initial = futureDraft,
                    types = snap.types,
                    onDismiss = {},
                    onSave = {},
                    onDelete = {},
                    allEvents = snap.events,
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Also add to Calendar").performClick()
        compose.waitForIdle()
        compose.onNode(isDialog()).captureRoboImage("$OUT/event_editor_future_calendar.png")
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h915dp-xxhdpi", application = NewFeaturesSeededApp::class)
class QuickLogSheetScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<QuickLogActivity>()

    @Test
    fun quickLogSheet() {
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("$OUT/quick_log_sheet.png")
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi", application = NewFeaturesSeededApp::class)
class NarrowAccessibilityScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun narrowScreensAtLargeFontScale() {
        val app = RuntimeEnvironment.getApplication() as NewFeaturesSeededApp
        val vm = AppViewModel(app)
        compose.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 1.3f),
            ) {
                EventTrackerTheme {
                    AppRoot(vm = vm)
                }
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("$OUT/narrow_home.png")

        compose.onNodeWithText("Events").performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("$OUT/narrow_events.png")

        compose.onNodeWithText("Types").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Oil change").performClick()
        compose.waitForIdle()
        compose.onNode(isDialog()).captureRoboImage("$OUT/narrow_type_editor.png")
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Quick add").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("New event").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("Haircut").onLast().performClick()
        compose.waitForIdle()
        compose.onNode(isDialog()).captureRoboImage("$OUT/narrow_editor.png")
    }

    @Test
    fun narrowFutureEventEditorAtLargeFontScale() {
        val app = RuntimeEnvironment.getApplication() as NewFeaturesSeededApp
        val vm = AppViewModel(app)
        val snap = app.container.repository.snapshot.value
        val futureDraft = EventDraft(
            id = null,
            typeId = "dentist",
            timestamp = nowEpochSeconds() + 3 * 86_400L,
            note = "Semi-annual cleaning at Dr. Patel",
            attachment = null,
        )
        compose.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 1.3f),
            ) {
                EventTrackerTheme {
                    EventEditor(
                        vm = vm,
                        initial = futureDraft,
                        types = snap.types,
                        onDismiss = {},
                        onSave = {},
                        onDelete = {},
                        allEvents = snap.events,
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Also add to Calendar").performClick()
        compose.waitForIdle()
        compose.onNode(isDialog()).captureRoboImage("$OUT/narrow_editor_future_calendar.png")
    }
}

/** Seeded app highlighting upcoming/expiring sections, quick entry, auto-delta, starred vault, and workspaces. */
class EverydayConvenienceSeededApp : EventTrackerApp() {
    override fun createContainer(): AppContainer {
        seed(this)
        return AppContainer(this, connectToGoogle = false)
    }

    companion object {
        fun seed(ctx: Context) {
            ctx.getSharedPreferences("eventtracker", Context.MODE_PRIVATE)
                .edit()
                .putString("account", "me@gmail.com")
                .putBoolean("compress_photos", true)
                .commit()

            val wsStore = io.github.ddastoor.eventtracker.data.WorkspaceStore(ctx)
            wsStore.clear()
            wsStore.addWorkspace(
                io.github.ddastoor.eventtracker.data.Workspace(
                    id = "family",
                    name = "Family",
                    spreadsheetId = "1FamilySharedSheetId12345",
                ),
            )

            val now = System.currentTimeMillis() / 1000
            val day = 86_400L
            val types = listOf(
                EventType(
                    id = "oil",
                    name = "Oil change",
                    color = 0xFFE08A1E,
                    emoji = "🚗",
                    isPreset = true,
                    createdAt = now - 400 * day,
                    reminderDays = 90,
                    cooldownMinutes = 15,
                    defaultUnit = "km",
                ),
                EventType(
                    id = "dentist",
                    name = "Dentist",
                    color = 0xFF7B4FC9,
                    emoji = "🦷",
                    isPreset = true,
                    createdAt = now - 400 * day,
                    reminderDays = 180,
                ),
                EventType(
                    id = "insurance",
                    name = "Car insurance",
                    color = 0xFFD3455B,
                    emoji = "🛡️",
                    isPreset = false,
                    createdAt = now - 400 * day,
                ),
                EventType(
                    id = "haircut",
                    name = "Haircut",
                    color = 0xFF1E5AA8,
                    emoji = "✂️",
                    isPreset = false,
                    createdAt = now - 400 * day,
                    reminderDays = 30,
                ),
            )
            val events = listOf(
                Event(
                    id = "e_dentist_upcoming",
                    timestamp = now + 4 * day,
                    typeId = "dentist",
                    note = "Semi-annual checkup with Dr. Patel",
                ),
                Event(
                    id = "e_oil_latest",
                    timestamp = now - 2 * 3600L,
                    typeId = "oil",
                    note = "Full synthetic 5W-30 at Bosch Auto Care",
                    attachment = Attachment("oilReceiptId123", "oil-service-receipt.png", "image/png"),
                    expiresAt = now + 18 * day + 3600L,
                    isStarred = true,
                    numericValue = 47_800.0,
                    valueUnit = "km",
                ),
                Event(
                    id = "e_oil_prev",
                    timestamp = now - 90 * day,
                    typeId = "oil",
                    note = "Regular oil service",
                    numericValue = 42_150.0,
                    valueUnit = "km",
                ),
                Event(
                    id = "e_insurance_expiring",
                    timestamp = now - 350 * day,
                    typeId = "insurance",
                    note = "Comprehensive policy #88412",
                    expiresAt = now + 12 * day + 3600L,
                    isStarred = true,
                ),
                Event(
                    id = "e_haircut_past",
                    timestamp = now - 36 * day,
                    typeId = "haircut",
                    note = "Fade with Sam",
                ),
            )
            LocalStore(File(ctx.filesDir, "data")).saveSnapshot(Snapshot(types, events))
            writeReceipt(File(ctx.cacheDir, "attachments/oilReceiptId123"))
        }

        private fun writeReceipt(file: File) {
            file.parentFile!!.mkdirs()
            val bmp = Bitmap.createBitmap(600, 720, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.drawColor(0xFFFDFBF5.toInt())
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFF222222.toInt()
                textSize = 32f
                typeface = Typeface.MONOSPACE
            }
            val lines = listOf(
                "  BOSCH AUTO CARE", "  -----------------", "",
                "Synthetic 5W-30    65.00", "Oil Filter         15.00", "",
                "TOTAL             $80.00", "", "Odometer: 47,800 km", "Next due: 90 days",
            )
            lines.forEachIndexed { i, s -> c.drawText(s, 36f, 72f + i * 48f, p) }
            file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h915dp-xxhdpi", application = EverydayConvenienceSeededApp::class)
class EverydayConvenienceScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun everydayConvenienceScreens() {
        compose.waitForIdle()
        // 1. Home with quick entry bar, search icon, Upcoming, and Expiring soon sections
        compose.onRoot().captureRoboImage("$OUT/home_upcoming_and_quickbar.png")

        // 2. Events with Starred filter chip, auto-delta (+5,650 km), expiry chip, and Saved offline
        compose.onNodeWithText("Events").performClick()
        compose.waitForIdle()
        // Move from future Dentist (1 / 5) to starred Oil change (2 / 5) to show delta + expiry + star + receipt
        compose.onNodeWithContentDescription("Next (older) event").performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("$OUT/events_starred_delta_expiry.png")

        // 3. SettingsDialog scrolled to show Optimize photo size + Workspaces (Personal / Family)
        compose.onNodeWithContentDescription("Settings").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("New shared").performScrollTo()
        compose.waitForIdle()
        compose.onNode(isDialog()).captureRoboImage("$OUT/settings_workspaces_compress.png")
        compose.onNodeWithText("Close").performClick()
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h915dp-xxhdpi", application = EverydayConvenienceSeededApp::class)
class EverydayConvenienceEditorScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun eventEditorSmartChipsExpiryAndValue() {
        val app = RuntimeEnvironment.getApplication() as EverydayConvenienceSeededApp
        val vm = AppViewModel(app)
        val snap = app.container.repository.snapshot.value
        val now = nowEpochSeconds()
        val draft = EventDraft(
            id = null,
            typeId = "oil",
            timestamp = now - 3600L,
            note = "Service booked for 20 Dec at 4:30 pm at Bosch",
            attachment = null,
            expiresAt = now + 365 * 86_400L,
            isStarred = true,
            numericValue = 47_800.0,
            valueUnit = "km",
        )
        compose.setContent {
            EventTrackerTheme {
                EventEditor(
                    vm = vm,
                    initial = draft,
                    types = snap.types,
                    onDismiss = {},
                    onSave = {},
                    onDelete = {},
                    allEvents = snap.events,
                )
            }
        }
        compose.waitForIdle()
        compose.onNode(isDialog()).captureRoboImage("$OUT/event_editor_smart_chips_expiry_value.png")
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi", application = EverydayConvenienceSeededApp::class)
class NarrowEverydayConvenienceScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun narrowEverydayConvenienceAtLargeFontScale() {
        val app = RuntimeEnvironment.getApplication() as EverydayConvenienceSeededApp
        val vm = AppViewModel(app)
        compose.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 1.3f),
            ) {
                EventTrackerTheme {
                    AppRoot(vm = vm)
                }
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("$OUT/narrow_home_upcoming.png")

        compose.onNodeWithText("Events").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Next (older) event").performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("$OUT/narrow_events_starred_delta.png")
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h915dp-xxhdpi", application = EverydayConvenienceSeededApp::class)
class TwoWaySyncScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun eventEditorTwoWaySync() {
        val app = RuntimeEnvironment.getApplication() as EverydayConvenienceSeededApp
        val vm = AppViewModel(app)
        val snap = app.container.repository.snapshot.value
        val draft = EventDraft(
            id = "e_dentist_upcoming",
            typeId = "dentist",
            timestamp = nowEpochSeconds() + 4 * 86_400L,
            note = "Semi-annual checkup with Dr. Patel",
            attachment = null,
            calendarEventId = 1042L,
            googleTaskId = "gtask_1042",
        )
        compose.setContent {
            EventTrackerTheme {
                EventEditor(
                    vm = vm,
                    initial = draft,
                    types = snap.types,
                    onDismiss = {},
                    onSave = {},
                    onDelete = {},
                    allEvents = snap.events,
                    calendarSyncEnabled = true,
                    tasksSyncEnabled = true,
                )
            }
        }
        compose.waitForIdle()
        compose.onNode(isDialog()).captureRoboImage("$OUT/event_editor_two_way_sync.png")
    }

    @Test
    fun settingsTwoWaySync() {
        val app = RuntimeEnvironment.getApplication() as EverydayConvenienceSeededApp
        app.container.setCalendarSyncEnabled(true)
        app.container.setTasksSyncEnabled(true)
        val vm = AppViewModel(app)
        compose.setContent {
            EventTrackerTheme {
                AppRoot(vm = vm)
            }
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Settings").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("2-way Google Tasks sync").performScrollTo()
        compose.waitForIdle()
        compose.onNode(isDialog()).captureRoboImage("$OUT/settings_two_way_sync.png")
    }

    @Test
    fun eventEditorCalendarAutoLinkComposer() {
        val app = RuntimeEnvironment.getApplication() as EverydayConvenienceSeededApp
        val vm = AppViewModel(app)
        val snap = app.container.repository.snapshot.value
        val draft = EventDraft(
            id = null,
            typeId = "dentist",
            timestamp = nowEpochSeconds() + 4 * 86_400L,
            note = "Semi-annual checkup with Dr. Patel",
            attachment = null,
        )
        compose.setContent {
            EventTrackerTheme {
                EventEditor(
                    vm = vm,
                    initial = draft,
                    types = snap.types,
                    onDismiss = {},
                    onSave = {},
                    onDelete = {},
                    allEvents = snap.events,
                    calendarSyncEnabled = true,
                    tasksSyncEnabled = true,
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Also add to Calendar").performClick()
        compose.waitForIdle()
        compose.onNode(isDialog()).captureRoboImage("$OUT/event_editor_calendar_autolink.png")
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi", application = EverydayConvenienceSeededApp::class)
class NarrowTwoWaySyncScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun narrowEventEditorTwoWaySyncAtLargeFontScale() {
        val app = RuntimeEnvironment.getApplication() as EverydayConvenienceSeededApp
        val vm = AppViewModel(app)
        val snap = app.container.repository.snapshot.value
        val draft = EventDraft(
            id = "e_dentist_upcoming",
            typeId = "dentist",
            timestamp = nowEpochSeconds() + 4 * 86_400L,
            note = "Semi-annual checkup with Dr. Patel",
            attachment = null,
            calendarEventId = 1042L,
            googleTaskId = "gtask_1042",
        )
        compose.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 1.3f),
            ) {
                EventTrackerTheme {
                    EventEditor(
                        vm = vm,
                        initial = draft,
                        types = snap.types,
                        onDismiss = {},
                        onSave = {},
                        onDelete = {},
                        allEvents = snap.events,
                        calendarSyncEnabled = true,
                        tasksSyncEnabled = true,
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Also add to Calendar").performScrollTo()
        compose.waitForIdle()
        compose.onNode(isDialog()).captureRoboImage("$OUT/narrow_editor_two_way_sync.png")
    }

    @Test
    fun narrowEventEditorCalendarAutoLinkAtLargeFontScale() {
        val app = RuntimeEnvironment.getApplication() as EverydayConvenienceSeededApp
        val vm = AppViewModel(app)
        val snap = app.container.repository.snapshot.value
        val draft = EventDraft(
            id = null,
            typeId = "dentist",
            timestamp = nowEpochSeconds() + 4 * 86_400L,
            note = "Semi-annual checkup with Dr. Patel",
            attachment = null,
        )
        compose.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 1.3f),
            ) {
                EventTrackerTheme {
                    EventEditor(
                        vm = vm,
                        initial = draft,
                        types = snap.types,
                        onDismiss = {},
                        onSave = {},
                        onDelete = {},
                        allEvents = snap.events,
                        calendarSyncEnabled = true,
                        tasksSyncEnabled = true,
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Also add to Calendar").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNode(isDialog()).captureRoboImage("$OUT/narrow_editor_calendar_autolink.png")
    }
}
