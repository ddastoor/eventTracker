package io.github.ddastoor.eventtracker.widgets

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import io.github.ddastoor.eventtracker.EventTrackerApp
import io.github.ddastoor.eventtracker.MainActivity
import io.github.ddastoor.eventtracker.R
import io.github.ddastoor.eventtracker.data.Snapshot
import io.github.ddastoor.eventtracker.integrations.QuickLogActivity
import io.github.ddastoor.eventtracker.reminders.LogEventActionReceiver

/** Home screen widget displaying up to 6 one-tap event preset buttons. */
class QuickLogWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        updateWidgets(context, appWidgetManager, appWidgetIds)
    }

    companion object {
        private const val REQUEST_CODE_OPEN_APP = 4001
        private const val REQUEST_CODE_OPEN_QUICK_LOG = 4002
        private const val REQUEST_CODE_SLOT_BASE = 4100

        private val ROW_IDS = intArrayOf(
            R.id.widget_row_1,
            R.id.widget_row_2,
            R.id.widget_row_3,
        )

        private val SLOT_IDS = intArrayOf(
            R.id.widget_slot_0,
            R.id.widget_slot_1,
            R.id.widget_slot_2,
            R.id.widget_slot_3,
            R.id.widget_slot_4,
            R.id.widget_slot_5,
        )

        fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val component = ComponentName(context, QuickLogWidgetProvider::class.java)
            val ids = manager.getAppWidgetIds(component)
            if (ids.isNotEmpty()) {
                updateWidgets(context, manager, ids)
            }
        }

        private fun updateWidgets(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetIds: IntArray,
        ) {
            val snapshot = (context.applicationContext as? EventTrackerApp)
                ?.container
                ?.repository
                ?.snapshot
                ?.value
                ?: Snapshot()
            val presets = snapshot.types.filter { it.isPreset }.take(SLOT_IDS.size)

            val openAppIntent = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val openAppPending = PendingIntent.getActivity(
                context,
                REQUEST_CODE_OPEN_APP,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            val quickLogIntent = Intent(context, QuickLogActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val quickLogPending = PendingIntent.getActivity(
                context,
                REQUEST_CODE_OPEN_QUICK_LOG,
                quickLogIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            for (widgetId in appWidgetIds) {
                val views = RemoteViews(context.packageName, R.layout.widget_quick_log)
                views.setOnClickPendingIntent(R.id.widget_quick_log_title, openAppPending)
                views.setOnClickPendingIntent(R.id.widget_quick_log_more, quickLogPending)

                if (presets.isEmpty()) {
                    views.setViewVisibility(R.id.widget_quick_log_empty, View.VISIBLE)
                    views.setViewVisibility(R.id.widget_quick_log_grid, View.GONE)
                    views.setOnClickPendingIntent(R.id.widget_quick_log_empty, openAppPending)
                } else {
                    views.setViewVisibility(R.id.widget_quick_log_empty, View.GONE)
                    views.setViewVisibility(R.id.widget_quick_log_grid, View.VISIBLE)

                    for (rowIndex in ROW_IDS.indices) {
                        val firstSlotIndex = rowIndex * 2
                        val hasAnyInRow = firstSlotIndex < presets.size
                        views.setViewVisibility(
                            ROW_IDS[rowIndex],
                            if (hasAnyInRow) View.VISIBLE else View.GONE,
                        )
                    }

                    for (slotIndex in SLOT_IDS.indices) {
                        val slotId = SLOT_IDS[slotIndex]
                        val type = presets.getOrNull(slotIndex)
                        if (type == null) {
                            views.setViewVisibility(slotId, View.GONE)
                        } else {
                            views.setViewVisibility(slotId, View.VISIBLE)
                            val label = if (type.emoji.isNotBlank()) {
                                "${type.emoji} ${type.name}"
                            } else {
                                type.name
                            }
                            views.setTextViewText(slotId, label)

                            val logIntent = Intent(context, LogEventActionReceiver::class.java).apply {
                                action = LogEventActionReceiver.ACTION_LOG_EVENT
                                putExtra(LogEventActionReceiver.EXTRA_TYPE_ID, type.id)
                            }
                            val logPending = PendingIntent.getBroadcast(
                                context,
                                REQUEST_CODE_SLOT_BASE + slotIndex,
                                logIntent,
                                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                            )
                            views.setOnClickPendingIntent(slotId, logPending)
                        }
                    }
                }

                appWidgetManager.updateAppWidget(widgetId, views)
            }
        }
    }
}
