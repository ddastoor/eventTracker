package io.github.ddastoor.eventtracker.widgets

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import io.github.ddastoor.eventtracker.EventTrackerApp
import io.github.ddastoor.eventtracker.MainActivity
import io.github.ddastoor.eventtracker.R
import io.github.ddastoor.eventtracker.data.EventType
import io.github.ddastoor.eventtracker.data.Snapshot
import io.github.ddastoor.eventtracker.data.nowEpochSeconds
import io.github.ddastoor.eventtracker.stats.DueCalculator
import io.github.ddastoor.eventtracker.stats.DueState
import io.github.ddastoor.eventtracker.stats.DueStatus

/** Home screen widget displaying days since / due status for up to 5 event types. */
class StatusWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        updateWidgets(context, appWidgetManager, appWidgetIds)
    }

    companion object {
        private const val SECONDS_PER_DAY = 86_400L
        private const val REQUEST_CODE_OPEN_APP = 4201

        private val ROW_IDS = intArrayOf(
            R.id.widget_status_row_0,
            R.id.widget_status_row_1,
            R.id.widget_status_row_2,
            R.id.widget_status_row_3,
            R.id.widget_status_row_4,
        )

        private val NAME_IDS = intArrayOf(
            R.id.widget_status_name_0,
            R.id.widget_status_name_1,
            R.id.widget_status_name_2,
            R.id.widget_status_name_3,
            R.id.widget_status_name_4,
        )

        private val BADGE_IDS = intArrayOf(
            R.id.widget_status_badge_0,
            R.id.widget_status_badge_1,
            R.id.widget_status_badge_2,
            R.id.widget_status_badge_3,
            R.id.widget_status_badge_4,
        )

        fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val component = ComponentName(context, StatusWidgetProvider::class.java)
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
            val now = nowEpochSeconds()
            val dueMap = DueCalculator.computeAll(snapshot, now)

            val lastTimestampByType = HashMap<String, Long>()
            for (event in DueCalculator.pastEvents(snapshot.events, now)) {
                val prev = lastTimestampByType[event.typeId]
                if (prev == null || event.timestamp > prev) {
                    lastTimestampByType[event.typeId] = event.timestamp
                }
            }

            val candidates = snapshot.types.filter { it.isPreset }.ifEmpty { snapshot.types }
            val items = candidates
                .sortedWith(
                    compareBy<EventType> { duePriority(dueMap[it.id]) }
                        .thenBy { dueMap[it.id]?.daysUntilDue ?: Int.MAX_VALUE }
                        .thenBy { it.name.lowercase() },
                )
                .take(ROW_IDS.size)

            val openAppIntent = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val openAppPending = PendingIntent.getActivity(
                context,
                REQUEST_CODE_OPEN_APP,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            val defaultTextColor = ContextCompat.getColor(context, R.color.widget_text_secondary)
            val dueTextColor = ContextCompat.getColor(context, R.color.widget_due_text)
            val overdueTextColor = ContextCompat.getColor(context, R.color.widget_overdue_text)

            for (widgetId in appWidgetIds) {
                val views = RemoteViews(context.packageName, R.layout.widget_status)
                views.setOnClickPendingIntent(R.id.widget_status_header, openAppPending)
                views.setOnClickPendingIntent(R.id.widget_status_open, openAppPending)

                if (items.isEmpty()) {
                    views.setViewVisibility(R.id.widget_status_empty, View.VISIBLE)
                    views.setViewVisibility(R.id.widget_status_list, View.GONE)
                    views.setOnClickPendingIntent(R.id.widget_status_empty, openAppPending)
                } else {
                    views.setViewVisibility(R.id.widget_status_empty, View.GONE)
                    views.setViewVisibility(R.id.widget_status_list, View.VISIBLE)

                    for (index in ROW_IDS.indices) {
                        val rowId = ROW_IDS[index]
                        val type = items.getOrNull(index)
                        if (type == null) {
                            views.setViewVisibility(rowId, View.GONE)
                        } else {
                            views.setViewVisibility(rowId, View.VISIBLE)
                            val label = if (type.emoji.isNotBlank()) {
                                "${type.emoji} ${type.name}"
                            } else {
                                type.name
                            }
                            views.setTextViewText(NAME_IDS[index], label)

                            val due = dueMap[type.id]
                            val lastTs = lastTimestampByType[type.id]
                            val (badgeText, badgeBgRes, badgeColor) = formatBadge(
                                due = due,
                                lastTimestamp = lastTs,
                                nowEpochSeconds = now,
                                defaultColor = defaultTextColor,
                                dueColor = dueTextColor,
                                overdueColor = overdueTextColor,
                            )
                            val badgeId = BADGE_IDS[index]
                            views.setTextViewText(badgeId, badgeText)
                            views.setInt(badgeId, "setBackgroundResource", badgeBgRes)
                            views.setTextColor(badgeId, badgeColor)
                            views.setOnClickPendingIntent(rowId, openAppPending)
                        }
                    }
                }

                appWidgetManager.updateAppWidget(widgetId, views)
            }
        }

        private fun duePriority(due: DueStatus?): Int = when (due?.state) {
            DueState.OVERDUE -> 0
            DueState.DUE_SOON -> 1
            DueState.OK -> 2
            DueState.NONE, null -> 3
        }

        private fun formatBadge(
            due: DueStatus?,
            lastTimestamp: Long?,
            nowEpochSeconds: Long,
            defaultColor: Int,
            dueColor: Int,
            overdueColor: Int,
        ): Triple<String, Int, Int> = when {
            due != null && due.state == DueState.OVERDUE -> Triple(
                "Overdue ${-due.daysUntilDue}d",
                R.drawable.widget_tile_overdue_bg,
                overdueColor,
            )
            due != null && due.state == DueState.DUE_SOON -> Triple(
                if (due.daysUntilDue <= 0) "Due today" else "Due in ${due.daysUntilDue}d",
                R.drawable.widget_tile_due_bg,
                dueColor,
            )
            lastTimestamp != null -> {
                val daysAgo = ((nowEpochSeconds - lastTimestamp) / SECONDS_PER_DAY)
                    .toInt()
                    .coerceAtLeast(0)
                val label = if (daysAgo == 0) "Today" else "${daysAgo}d ago"
                Triple(label, R.drawable.widget_tile_bg, defaultColor)
            }
            else -> Triple("Never", R.drawable.widget_tile_bg, defaultColor)
        }
    }
}
