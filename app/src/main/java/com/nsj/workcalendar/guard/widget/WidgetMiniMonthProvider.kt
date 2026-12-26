package com.nsj.workcalendar.guard.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import com.nsj.workcalendar.guard.R
import com.nsj.workcalendar.guard.data.CalendarRepository
import com.nsj.workcalendar.guard.ui.MainActivity
import java.time.LocalDate
import java.time.YearMonth

class WidgetMiniMonthProvider : AppWidgetProvider() {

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
        private val NUM_IDS = intArrayOf(
            R.id.wm_num_0, R.id.wm_num_1, R.id.wm_num_2, R.id.wm_num_3, R.id.wm_num_4, R.id.wm_num_5, R.id.wm_num_6,
            R.id.wm_num_7, R.id.wm_num_8, R.id.wm_num_9, R.id.wm_num_10, R.id.wm_num_11, R.id.wm_num_12, R.id.wm_num_13,
            R.id.wm_num_14, R.id.wm_num_15, R.id.wm_num_16, R.id.wm_num_17, R.id.wm_num_18, R.id.wm_num_19, R.id.wm_num_20,
            R.id.wm_num_21, R.id.wm_num_22, R.id.wm_num_23, R.id.wm_num_24, R.id.wm_num_25, R.id.wm_num_26, R.id.wm_num_27,
            R.id.wm_num_28, R.id.wm_num_29, R.id.wm_num_30, R.id.wm_num_31, R.id.wm_num_32, R.id.wm_num_33, R.id.wm_num_34,
            R.id.wm_num_35, R.id.wm_num_36, R.id.wm_num_37, R.id.wm_num_38, R.id.wm_num_39, R.id.wm_num_40, R.id.wm_num_41
        )

        fun updateWidget(context: Context, mgr: AppWidgetManager, appWidgetId: Int) {
            val rv = RemoteViews(context.packageName, R.layout.widget_mini_month)
            WidgetRenderHelper.applyWidgetBackground(context, rv)
            val repo = CalendarRepository(context)
            val today = LocalDate.now()
            val ym = YearMonth.from(today)

            val options = mgr.getAppWidgetOptions(appWidgetId)
            val minWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 120)
            val numSp = if (minWidth >= 170) 11f else 9.5f

            val (workDays, _) = repo.getMonthStats(ym)
            rv.setTextViewText(R.id.tvMiniMonthTitle, "${ym.year}年${ym.monthValue}月")
            rv.setTextViewText(R.id.tvMiniMonthBadge, "工${workDays}")

            val firstDay = ym.atDay(1)
            val offset = firstDay.dayOfWeek.value % 7 // Sunday = 0
            val daysInMonth = ym.lengthOfMonth()
            val needRow6 = offset + daysInMonth > 35

            for (i in 0 until 42) {
                val dayNum = i - offset + 1
                if (dayNum in 1..daysInMonth) {
                    val date = ym.atDay(dayNum)
                    val info = repo.getDayInfo(date)
                    val isToday = date == today
                    rv.setViewVisibility(NUM_IDS[i], View.VISIBLE)
                    rv.setTextViewText(NUM_IDS[i], dayNum.toString())
                    rv.setTextViewTextSize(NUM_IDS[i], TypedValue.COMPLEX_UNIT_DIP, numSp)
                    rv.setInt(NUM_IDS[i], "setBackgroundResource", WidgetRenderHelper.cellBg(info, isToday))
                    WidgetRenderHelper.setDayNightTextColor(context, rv, NUM_IDS[i], WidgetRenderHelper.cellNumColorRes(info, isToday))
                } else {
                    rv.setViewVisibility(NUM_IDS[i], View.INVISIBLE)
                    rv.setTextViewText(NUM_IDS[i], "")
                }
            }
            rv.setViewVisibility(R.id.wm_row_5, if (needRow6) View.VISIBLE else View.GONE)

            rv.setOnClickPendingIntent(
                R.id.miniMonthRoot,
                WidgetRenderHelper.openMainIntent(context, 7400 + appWidgetId, MainActivity.TAB_CALENDAR)
            )
            mgr.updateAppWidget(appWidgetId, rv)
        }
    }
}
