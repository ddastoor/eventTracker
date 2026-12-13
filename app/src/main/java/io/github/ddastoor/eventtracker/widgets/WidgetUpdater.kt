package io.github.ddastoor.eventtracker.widgets

import android.content.Context

/** Refreshes all Event Tracker home screen widgets safely. */
object WidgetUpdater {
    fun updateAll(context: Context) {
        runCatching { QuickLogWidgetProvider.updateAll(context) }
        runCatching { StatusWidgetProvider.updateAll(context) }
    }
}
