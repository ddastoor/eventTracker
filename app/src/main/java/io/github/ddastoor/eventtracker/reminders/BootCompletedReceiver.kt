package io.github.ddastoor.eventtracker.reminders

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.ddastoor.eventtracker.EventTrackerApp

/**
 * Re-registers exact-time future-event alarms after device reboot or when exact-alarm permission
 * state changes on Android 12+. Kept separate from [FutureEventAlertReceiver] so internal
 * alarm/notification actions remain unexported.
 */
class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (
            action != Intent.ACTION_BOOT_COMPLETED &&
            action != AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
        ) {
            return
        }
        val container = (context.applicationContext as? EventTrackerApp)?.container ?: return
        FutureEventAlertScheduler.syncAll(context, container.repository.snapshot.value)
    }
}
