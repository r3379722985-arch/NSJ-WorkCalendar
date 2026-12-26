package com.nsj.workcalendar.guard.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.os.Bundle
import android.widget.RemoteViews
import com.nsj.workcalendar.guard.R
import com.nsj.workcalendar.guard.data.CalendarRepository
import com.nsj.workcalendar.guard.ui.MainActivity
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

class WidgetWeekStripProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        appWidgetIds.forEach { updateWidget(context, appWidgetManager, it) }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        updateWidget(context, appWidgetManager, appWidgetId)
    }

    companion object {
        private val COL_IDS = intArrayOf(
            R.id.ww_col_0, R.id.ww_col_1, R.id.ww_col_2, R.id.ww_col_3,
            R.id.ww_col_4, R.id.ww_col_5, R.id.ww_col_6
        )
        private val WK_IDS = intArrayOf(
            R.id.ww_wk_0, R.id.ww_wk_1, R.id.ww_wk_2, R.id.ww_wk_3,
            R.id.ww_wk_4, R.id.ww_wk_5, R.id.ww_wk_6
        )
        private val NUM_IDS = intArrayOf(
            R.id.ww_num_0, R.id.ww_num_1, R.id.ww_num_2, R.id.ww_num_3,
            R.id.ww_num_4, R.id.ww_num_5, R.id.ww_num_6
        )
        private val TAG_IDS = intArrayOf(
            R.id.ww_tag_0, R.id.ww_tag_1, R.id.ww_tag_2, R.id.ww_tag_3,
            R.id.ww_tag_4, R.id.ww_tag_5, R.id.ww_tag_6
        )

        fun updateWidget(context: Context, mgr: AppWidgetManager, appWidgetId: Int) {
            val rv = RemoteViews(context.packageName, R.layout.widget_week_strip)
            WidgetRenderHelper.applyWidgetBackground(context, rv)
            val repo = CalendarRepository(context)
            val today = LocalDate.now()
            val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))


            for (i in 0 until 7) {
                val date = monday.plusDays(i.toLong())
                val info = repo.getDayInfo(date)
                val isToday = date == today
                val numColorRes = WidgetRenderHelper.cellNumColorRes(info, isToday)
                val tag = info.displayBadge.ifEmpty { if (info.isEffectiveWorkingDay) "班" else "休" }

                rv.setInt(COL_IDS[i], "setBackgroundResource", WidgetRenderHelper.cellBg(info, isToday))
                WidgetRenderHelper.setDayNightTextColor(context, rv, WK_IDS[i], if (isToday) R.color.widget_text_today else R.color.widget_text_muted)
                rv.setTextViewText(NUM_IDS[i], date.dayOfMonth.toString())
                WidgetRenderHelper.setDayNightTextColor(context, rv, NUM_IDS[i], numColorRes)
                rv.setTextViewText(TAG_IDS[i], tag)
                WidgetRenderHelper.setDayNightTextColor(context, rv, TAG_IDS[i], numColorRes)
            }

            rv.setOnClickPendingIntent(
                R.id.weekStripRoot,
                WidgetRenderHelper.openMainIntent(context, 7900 + appWidgetId, MainActivity.TAB_CALENDAR)
            )
            mgr.updateAppWidget(appWidgetId, rv)
        }
    }
}
