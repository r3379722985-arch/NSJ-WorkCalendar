package com.nsj.workcalendar.guard.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context

object WidgetUpdater {

    fun updateAll(context: Context) {
        val mgr = AppWidgetManager.getInstance(context)
        updateProvider(context, mgr, WidgetTodayBriefProvider::class.java) { ids ->
            ids.forEach { WidgetTodayBriefProvider.updateWidget(context, mgr, it) }
        }
        updateProvider(context, mgr, WidgetTodayStatusProvider::class.java) { ids ->
            ids.forEach { WidgetTodayStatusProvider.updateWidget(context, mgr, it) }
        }
        updateProvider(context, mgr, WidgetMiniMonthProvider::class.java) { ids ->
            ids.forEach { WidgetMiniMonthProvider.updateWidget(context, mgr, it) }
        }
        updateProvider(context, mgr, WidgetMonthStandardProvider::class.java) { ids ->
            ids.forEach { WidgetMonthStandardProvider.updateWidget(context, mgr, it) }
        }
        updateProvider(context, mgr, WidgetWeekStripProvider::class.java) { ids ->
            ids.forEach { WidgetWeekStripProvider.updateWidget(context, mgr, it) }
        }
        updateProvider(context, mgr, WidgetMonthLargeProvider::class.java) { ids ->
            ids.forEach { WidgetMonthLargeProvider.updateWidget(context, mgr, it) }
        }
    }

    private fun updateProvider(
        context: Context,
        mgr: AppWidgetManager,
        cls: Class<*>,
        updater: (IntArray) -> Unit
    ) {
        try {
            val ids = mgr.getAppWidgetIds(ComponentName(context, cls))
            if (ids.isNotEmpty()) updater(ids)
        } catch (_: Exception) {
        }
    }
}
