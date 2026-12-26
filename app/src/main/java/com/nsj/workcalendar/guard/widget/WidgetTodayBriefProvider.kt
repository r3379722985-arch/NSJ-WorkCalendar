package com.nsj.workcalendar.guard.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.os.Bundle
import android.util.TypedValue
import android.widget.RemoteViews
import com.nsj.workcalendar.guard.R
import com.nsj.workcalendar.guard.data.CalendarRepository
import com.nsj.workcalendar.guard.data.LunarCalendar
import com.nsj.workcalendar.guard.ui.MainActivity
import java.time.LocalDate

class WidgetTodayBriefProvider : AppWidgetProvider() {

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
        fun updateWidget(context: Context, mgr: AppWidgetManager, appWidgetId: Int) {
            val rv = RemoteViews(context.packageName, R.layout.widget_today_brief)
            WidgetRenderHelper.applyWidgetBackground(context, rv)

            val repo = CalendarRepository(context)
            val today = LocalDate.now()
            val info = repo.getDayInfo(today)

            val options = mgr.getAppWidgetOptions(appWidgetId)
            val minWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 110)
            val compact = minWidth < 130

            rv.setTextViewText(
                R.id.tvBriefDate,
                "${today.monthValue}/${today.dayOfMonth} ${WidgetRenderHelper.weekdayCn(today)}"
            )
            rv.setTextViewTextSize(R.id.tvBriefDate, TypedValue.COMPLEX_UNIT_DIP, if (compact) 12f else 13f)

            val badgeText = info.displayBadge.ifEmpty { if (info.isEffectiveWorkingDay) "班" else "休" }
            val (badgeBg, badgeColorRes) = WidgetRenderHelper.badgeStyleRes(info)
            rv.setTextViewText(R.id.tvBriefBadge, badgeText)
            rv.setInt(R.id.tvBriefBadge, "setBackgroundResource", badgeBg)
            WidgetRenderHelper.setDayNightTextColor(context, rv, R.id.tvBriefBadge, badgeColorRes)

            val lunar = LunarCalendar.fromSolar(today)?.shortLabel().orEmpty()
            val countdown = repo.getCountdownText(today)
            val subText = if (lunar.isNotEmpty()) "$lunar · $countdown" else countdown
            rv.setTextViewText(R.id.tvBriefSubInfo, subText)

            rv.setOnClickPendingIntent(
                R.id.briefWidgetRoot,
                WidgetRenderHelper.openMainIntent(context, 7100 + appWidgetId, MainActivity.TAB_CALENDAR)
            )
            mgr.updateAppWidget(appWidgetId, rv)
        }
    }
}
