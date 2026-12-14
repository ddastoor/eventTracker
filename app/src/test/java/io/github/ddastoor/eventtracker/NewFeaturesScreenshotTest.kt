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
