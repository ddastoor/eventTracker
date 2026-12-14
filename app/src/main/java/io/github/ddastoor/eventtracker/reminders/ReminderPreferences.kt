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

    fun snoozedUntilDay(typeId: String): Long = prefs.getLong(snoozeKey(typeId), Long.MIN_VALUE)

    fun snoozeType(typeId: String, untilEpochDay: Long) {
        prefs.edit { putLong(snoozeKey(typeId), untilEpochDay) }
    }

    fun clearSnooze(typeId: String) {
        prefs.edit { remove(snoozeKey(typeId)) }
    }

    fun lastExpiryNotifiedDay(eventId: String): Long = prefs.getLong(expiryNotifiedKey(eventId), Long.MIN_VALUE)

    fun markExpiryNotified(eventId: String, epochDay: Long) {
        prefs.edit { putLong(expiryNotifiedKey(eventId), epochDay) }
    }

    fun clear() {
        prefs.edit { clear() }
    }

    private fun notifiedKey(typeId: String): String = "$KEY_NOTIFIED_PREFIX$typeId"

    private fun snoozeKey(typeId: String): String = "$KEY_SNOOZE_PREFIX$typeId"

    private fun expiryNotifiedKey(eventId: String): String = "$KEY_EXPIRY_NOTIFIED_PREFIX$eventId"

    companion object {
        private const val PREFS_NAME = "eventtracker_reminders"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_NOTIFIED_PREFIX = "notified_day_"
        private const val KEY_SNOOZE_PREFIX = "snoozed_until_"
        private const val KEY_EXPIRY_NOTIFIED_PREFIX = "expiry_notified_day_"
    }
}
