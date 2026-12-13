package io.github.ddastoor.eventtracker.reminders

import android.content.Context
import androidx.core.content.edit

class ReminderPreferences(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var isEnabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(value) = prefs.edit { putBoolean(KEY_ENABLED, value) }

    fun lastNotifiedDay(typeId: String): Long = prefs.getLong(notifiedKey(typeId), Long.MIN_VALUE)

    fun markNotified(typeId: String, epochDay: Long) {
        prefs.edit { putLong(notifiedKey(typeId), epochDay) }
    }

    fun clear() {
        prefs.edit { clear() }
    }

    private fun notifiedKey(typeId: String): String = "$KEY_NOTIFIED_PREFIX$typeId"

    companion object {
        private const val PREFS_NAME = "eventtracker_reminders"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_NOTIFIED_PREFIX = "notified_day_"
    }
}
