package io.github.ddastoor.eventtracker.reminders

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.ddastoor.eventtracker.EventTrackerApp

/**
 * Re-registers exact-time future-event alarms after device reboot. Kept separate from
 * [FutureEventAlertReceiver] so internal alarm/notification actions remain unexported.
 */
class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val container = (context.applicationContext as? EventTrackerApp)?.container ?: return
        FutureEventAlertScheduler.syncAll(context, container.repository.snapshot.value)
    }
}
