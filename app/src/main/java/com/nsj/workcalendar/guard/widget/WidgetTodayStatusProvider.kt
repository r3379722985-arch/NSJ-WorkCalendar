package com.nsj.workcalendar.guard.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.os.Bundle
import android.widget.RemoteViews
import com.nsj.workcalendar.guard.R
import com.nsj.workcalendar.guard.data.CalendarRepository
import com.nsj.workcalendar.guard.data.LunarCalendar
import com.nsj.workcalendar.guard.ui.MainActivity
import java.time.LocalDate
import java.time.YearMonth

class WidgetTodayStatusProvider : AppWidgetProvider() {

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
            val rv = RemoteViews(context.packageName, R.layout.widget_today_status)
            WidgetRenderHelper.applyWidgetBackground(context, rv)

            val repo = CalendarRepository(context)
            val today = LocalDate.now()
            val info = repo.getDayInfo(today)

            rv.setTextViewText(
                R.id.tvTodayWidgetDate,
                "${today.monthValue}月${today.dayOfMonth}日 ${WidgetRenderHelper.weekdayCn(today)}"
            )
            val (badgeBg, badgeColorRes) = WidgetRenderHelper.badgeStyleRes(info)
            rv.setTextViewText(R.id.tvTodayWidgetBadge, info.displayLabel)
            rv.setInt(R.id.tvTodayWidgetBadge, "setBackgroundResource", badgeBg)
            WidgetRenderHelper.setDayNightTextColor(context, rv, R.id.tvTodayWidgetBadge, badgeColorRes)

            val lunar = LunarCalendar.fromSolar(today)?.fullLabel().orEmpty()
            val note = info.note.trim()
            val subLine = when {
                lunar.isNotEmpty() && note.isNotEmpty() -> "$lunar · $note"
                lunar.isNotEmpty() -> lunar
                note.isNotEmpty() -> note
                else -> repo.getNextAlarmSummary()
            }
            rv.setTextViewText(R.id.tvTodayWidgetLunar, subLine)
            rv.setTextViewText(R.id.tvTodayWidgetCountdown, repo.getCountdownText(today))

            val (mWork, mTotal) = repo.getMonthStats(YearMonth.from(today))
            val mRest = (mTotal - mWork).coerceAtLeast(0)
            rv.setTextViewText(R.id.tvTodayWidgetMonthSummary, "本月 工$mWork · 休$mRest")

            rv.setOnClickPendingIntent(
                R.id.todayWidgetRoot,
                WidgetRenderHelper.openMainIntent(context, 7200 + appWidgetId, MainActivity.TAB_CALENDAR)
            )
            mgr.updateAppWidget(appWidgetId, rv)
        }
    }
}
