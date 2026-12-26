package com.nsj.workcalendar.guard.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import com.nsj.workcalendar.guard.R
import com.nsj.workcalendar.guard.data.CalendarRepository
import com.nsj.workcalendar.guard.todo.TodoMemoItem
import com.nsj.workcalendar.guard.todo.TodoMemoStore
import com.nsj.workcalendar.guard.todo.TodoRecurrenceEngine
import com.nsj.workcalendar.guard.todo.TodoWidgetActionReceiver
import com.nsj.workcalendar.guard.ui.MainActivity
import java.time.LocalDate
import java.time.YearMonth

/**

4×3 大尺寸月历小组件：

日历格子保留休/班/假样式，叠加轻量待办圆点 wl_dot_0..41；

底部展示最多 2 行今日或近期高优待办，勾选直连 TodoWidgetActionReceiver，

点击待办标题/空态直达 MainActivity.TAB_TODO。
*/
class WidgetMonthLargeProvider : AppWidgetProvider() {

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

override fun onReceive(context: Context, intent: Intent) {
    super.onReceive(context, intent)
    val action = intent.action ?: return
    val widgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
    if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return

    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val key = "lrg_$widgetId"
    val currentOffset = prefs.getInt(key, 0)
    val nextOffset = when (action) {
        ACTION_PREV -> currentOffset - 1
        ACTION_NEXT -> currentOffset + 1
        ACTION_TODAY -> 0
        else -> return
    }
    prefs.edit().putInt(key, nextOffset).apply()
    updateWidget(context, AppWidgetManager.getInstance(context), widgetId)
}

override fun onDeleted(context: Context, appWidgetIds: IntArray) {
    val edit = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
    appWidgetIds.forEach { edit.remove("lrg_$it") }
    edit.apply()
}

companion object {
    const val ACTION_PREV = "com.nsj.workcalendar.guard.ACTION_WIDGET_LRG_PREV"
    const val ACTION_NEXT = "com.nsj.workcalendar.guard.ACTION_WIDGET_LRG_NEXT"
    const val ACTION_TODAY = "com.nsj.workcalendar.guard.ACTION_WIDGET_LRG_TODAY"
    private const val PREFS_NAME = "widget_month_offsets"
    private const val REQ_NAV_BASE = 77000
    private const val REQ_TODO_OPEN_BASE = 78500

    private val CELL_IDS = intArrayOf(
        R.id.wl_cell_0, R.id.wl_cell_1, R.id.wl_cell_2, R.id.wl_cell_3, R.id.wl_cell_4, R.id.wl_cell_5, R.id.wl_cell_6,
        R.id.wl_cell_7, R.id.wl_cell_8, R.id.wl_cell_9, R.id.wl_cell_10, R.id.wl_cell_11, R.id.wl_cell_12, R.id.wl_cell_13,
        R.id.wl_cell_14, R.id.wl_cell_15, R.id.wl_cell_16, R.id.wl_cell_17, R.id.wl_cell_18, R.id.wl_cell_19, R.id.wl_cell_20,
        R.id.wl_cell_21, R.id.wl_cell_22, R.id.wl_cell_23, R.id.wl_cell_24, R.id.wl_cell_25, R.id.wl_cell_26, R.id.wl_cell_27,
        R.id.wl_cell_28, R.id.wl_cell_29, R.id.wl_cell_30, R.id.wl_cell_31, R.id.wl_cell_32, R.id.wl_cell_33, R.id.wl_cell_34,
        R.id.wl_cell_35, R.id.wl_cell_36, R.id.wl_cell_37, R.id.wl_cell_38, R.id.wl_cell_39, R.id.wl_cell_40, R.id.wl_cell_41
    )
    private val NUM_IDS = intArrayOf(
        R.id.wl_num_0, R.id.wl_num_1, R.id.wl_num_2, R.id.wl_num_3, R.id.wl_num_4, R.id.wl_num_5, R.id.wl_num_6,
        R.id.wl_num_7, R.id.wl_num_8, R.id.wl_num_9, R.id.wl_num_10, R.id.wl_num_11, R.id.wl_num_12, R.id.wl_num_13,
        R.id.wl_num_14, R.id.wl_num_15, R.id.wl_num_16, R.id.wl_num_17, R.id.wl_num_18, R.id.wl_num_19, R.id.wl_num_20,
        R.id.wl_num_21, R.id.wl_num_22, R.id.wl_num_23, R.id.wl_num_24, R.id.wl_num_25, R.id.wl_num_26, R.id.wl_num_27,
        R.id.wl_num_28, R.id.wl_num_29, R.id.wl_num_30, R.id.wl_num_31, R.id.wl_num_32, R.id.wl_num_33, R.id.wl_num_34,
        R.id.wl_num_35, R.id.wl_num_36, R.id.wl_num_37, R.id.wl_num_38, R.id.wl_num_39, R.id.wl_num_40, R.id.wl_num_41
    )
    private val TAG_IDS = intArrayOf(
        R.id.wl_tag_0, R.id.wl_tag_1, R.id.wl_tag_2, R.id.wl_tag_3, R.id.wl_tag_4, R.id.wl_tag_5, R.id.wl_tag_6,
        R.id.wl_tag_7, R.id.wl_tag_8, R.id.wl_tag_9, R.id.wl_tag_10, R.id.wl_tag_11, R.id.wl_tag_12, R.id.wl_tag_13,
        R.id.wl_tag_14, R.id.wl_tag_15, R.id.wl_tag_16, R.id.wl_tag_17, R.id.wl_tag_18, R.id.wl_tag_19, R.id.wl_tag_20,
        R.id.wl_tag_21, R.id.wl_tag_22, R.id.wl_tag_23, R.id.wl_tag_24, R.id.wl_tag_25, R.id.wl_tag_26, R.id.wl_tag_27,
        R.id.wl_tag_28, R.id.wl_tag_29, R.id.wl_tag_30, R.id.wl_tag_31, R.id.wl_tag_32, R.id.wl_tag_33, R.id.wl_tag_34,
        R.id.wl_tag_35, R.id.wl_tag_36, R.id.wl_tag_37, R.id.wl_tag_38, R.id.wl_tag_39, R.id.wl_tag_40, R.id.wl_tag_41
    )
    private val DOT_IDS = intArrayOf(
        R.id.wl_dot_0, R.id.wl_dot_1, R.id.wl_dot_2, R.id.wl_dot_3, R.id.wl_dot_4, R.id.wl_dot_5, R.id.wl_dot_6,
        R.id.wl_dot_7, R.id.wl_dot_8, R.id.wl_dot_9, R.id.wl_dot_10, R.id.wl_dot_11, R.id.wl_dot_12, R.id.wl_dot_13,
        R.id.wl_dot_14, R.id.wl_dot_15, R.id.wl_dot_16, R.id.wl_dot_17, R.id.wl_dot_18, R.id.wl_dot_19, R.id.wl_dot_20,
        R.id.wl_dot_21, R.id.wl_dot_22, R.id.wl_dot_23, R.id.wl_dot_24, R.id.wl_dot_25, R.id.wl_dot_26, R.id.wl_dot_27,
        R.id.wl_dot_28, R.id.wl_dot_29, R.id.wl_dot_30, R.id.wl_dot_31, R.id.wl_dot_32, R.id.wl_dot_33, R.id.wl_dot_34,
        R.id.wl_dot_35, R.id.wl_dot_36, R.id.wl_dot_37, R.id.wl_dot_38, R.id.wl_dot_39, R.id.wl_dot_40, R.id.wl_dot_41
    )

    private val TODO_ROW_IDS = intArrayOf(R.id.wl_todo_row_0, R.id.wl_todo_row_1)
    private val TODO_CHECK_IDS = intArrayOf(R.id.wl_todo_check_0, R.id.wl_todo_check_1)
    private val TODO_TITLE_IDS = intArrayOf(R.id.wl_todo_title_0, R.id.wl_todo_title_1)
    private val TODO_META_IDS = intArrayOf(R.id.wl_todo_meta_0, R.id.wl_todo_meta_1)

    fun updateWidget(context: Context, mgr: AppWidgetManager, appWidgetId: Int) {
        val rv = RemoteViews(context.packageName, R.layout.widget_month_large)
        WidgetRenderHelper.applyWidgetBackground(context, rv)
        val repo = CalendarRepository(context)
        val today = LocalDate.now()
        val offsetMonths = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt("lrg_$appWidgetId", 0)
        val ym = YearMonth.from(today).plusMonths(offsetMonths.toLong())

        val options = mgr.getAppWidgetOptions(appWidgetId)
        val minWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250)
        val compact = minWidth < 210

        // 读取统一待办数据源并同步跨天/归档状态
        val todoStore = TodoMemoStore.getInstance(context)
        todoStore.syncForNewDay(today)
        val activeTodos = todoStore.getActiveItems()
        val isWorkday = TodoRecurrenceEngine.workdayPredicate(repo)
        val todoDatesInMonth = TodoRecurrenceEngine.computeTodoDatesInMonth(
            items = activeTodos,
            yearMonth = ym,
            isWorkday = isWorkday,
            today = today,
            onlyIncomplete = true,
            includeOverdueRolloverOnToday = true
        )

        val (workDays, totalDays) = repo.getMonthStats(ym)
        rv.setTextViewText(R.id.wl_title, "${ym.year}年${ym.monthValue}月")
        rv.setTextViewText(R.id.wl_stats, "工${workDays}/${totalDays}")

        val firstDay = ym.atDay(1)
        val startCol = firstDay.dayOfWeek.value % 7
        val daysInMonth = ym.lengthOfMonth()
        val needRow6 = startCol + daysInMonth > 35

        val numSp = if (compact) 10.5f else 12f
        val tagSp = if (compact) 7f else 8.5f

        for (i in 0 until 42) {
            val dayNum = i - startCol + 1
            if (dayNum in 1..daysInMonth) {
                val date = ym.atDay(dayNum)
                val info = repo.getDayInfo(date)
                val isToday = date == today
                val numColorRes = WidgetRenderHelper.cellNumColorRes(info, isToday)
                val tagText = WidgetRenderHelper.largeDayTag(info)
                val hasTodo = date in todoDatesInMonth

                rv.setViewVisibility(CELL_IDS[i], View.VISIBLE)
                rv.setInt(CELL_IDS[i], "setBackgroundResource", WidgetRenderHelper.cellBg(info, isToday))
                rv.setTextViewText(NUM_IDS[i], dayNum.toString())
                WidgetRenderHelper.setDayNightTextColor(context, rv, NUM_IDS[i], numColorRes)
                rv.setTextViewTextSize(NUM_IDS[i], TypedValue.COMPLEX_UNIT_DIP, numSp)

                rv.setTextViewText(TAG_IDS[i], tagText)
                WidgetRenderHelper.setDayNightTextColor(context, rv, TAG_IDS[i], numColorRes)
                rv.setTextViewTextSize(TAG_IDS[i], TypedValue.COMPLEX_UNIT_DIP, tagSp)
                rv.setViewVisibility(TAG_IDS[i], if (tagText.isEmpty()) View.GONE else View.VISIBLE)

                rv.setViewVisibility(DOT_IDS[i], if (hasTodo) View.VISIBLE else View.GONE)
            } else {
                rv.setViewVisibility(CELL_IDS[i], View.INVISIBLE)
                rv.setViewVisibility(DOT_IDS[i], View.GONE)
            }
        }
        rv.setViewVisibility(R.id.wl_row_5, if (needRow6) View.VISIBLE else View.GONE)

        // 绑定底部 2 行今日/近期高优待办与一键勾选
        bindTodoRows(
            context = context,
            rv = rv,
            appWidgetId = appWidgetId,
            activeTodos = activeTodos,
            today = today,
            isWorkday = isWorkday
        )

        rv.setOnClickPendingIntent(
            R.id.wl_prev,
            actionPendingIntent(context, ACTION_PREV, appWidgetId, REQ_NAV_BASE + appWidgetId * 6 + 0)
        )
        rv.setOnClickPendingIntent(
            R.id.wl_today,
            actionPendingIntent(context, ACTION_TODAY, appWidgetId, REQ_NAV_BASE + appWidgetId * 6 + 1)
        )
        rv.setOnClickPendingIntent(
            R.id.wl_next,
            actionPendingIntent(context, ACTION_NEXT, appWidgetId, REQ_NAV_BASE + appWidgetId * 6 + 2)
        )
        rv.setOnClickPendingIntent(
            R.id.wl_root,
            WidgetRenderHelper.openMainIntent(context, REQ_NAV_BASE + appWidgetId * 6 + 3, MainActivity.TAB_CALENDAR)
        )
        rv.setTextViewText(R.id.tvLargeWidgetCountdown, repo.getCountdownText(today))
        val mRest = (totalDays - workDays).coerceAtLeast(0)
        rv.setTextViewText(R.id.tvLargeWidgetMonthSummary, "本月 工$workDays · 休$mRest")
        rv.setOnClickPendingIntent(
            R.id.wlFooterBar,
            WidgetRenderHelper.openMainIntent(context, REQ_NAV_BASE + appWidgetId * 6 + 4, MainActivity.TAB_CALENDAR)
        )

        mgr.updateAppWidget(appWidgetId, rv)
    }

    private fun bindTodoRows(
        context: Context,
        rv: RemoteViews,
        appWidgetId: Int,
        activeTodos: List<TodoMemoItem>,
        today: LocalDate,
        isWorkday: (LocalDate) -> Boolean
    ) {
        val topTodos = TodoWidgetActionReceiver.selectWidgetTodos(
            items = activeTodos,
            today = today,
            isWorkday = isWorkday,
            maxCount = TODO_ROW_IDS.size
        )
        rv.setViewVisibility(R.id.wl_todo_container, View.VISIBLE)

        if (topTodos.isEmpty()) {
            rv.setViewVisibility(R.id.wl_todo_empty, View.VISIBLE)
            rv.setTextViewText(R.id.wl_todo_empty, "今日暂无待办")
            WidgetRenderHelper.setDayNightTextColor(context, rv, R.id.wl_todo_empty, R.color.widget_text_secondary)
            rv.setOnClickPendingIntent(
                R.id.wl_todo_empty,
                WidgetRenderHelper.openMainIntent(
                    context = context,
                    requestCode = REQ_TODO_OPEN_BASE + appWidgetId * 4 + 2,
                    tab = MainActivity.TAB_TODO
                )
            )
            for (rowId in TODO_ROW_IDS) {
                rv.setViewVisibility(rowId, View.GONE)
            }
            return
        }

        rv.setViewVisibility(R.id.wl_todo_empty, View.GONE)
        for (rowIndex in TODO_ROW_IDS.indices) {
            val display = topTodos.getOrNull(rowIndex)
            if (display == null) {
                rv.setViewVisibility(TODO_ROW_IDS[rowIndex], View.GONE)
                continue
            }
            rv.setViewVisibility(TODO_ROW_IDS[rowIndex], View.VISIBLE)
            rv.setTextViewText(TODO_CHECK_IDS[rowIndex], "○")
            WidgetRenderHelper.setDayNightTextColor(
                context,
                rv,
                TODO_CHECK_IDS[rowIndex],
                if (display.isUrgent) R.color.widget_text_statutory else R.color.widget_text_brand
            )

            rv.setTextViewText(TODO_TITLE_IDS[rowIndex], display.item.title)
            WidgetRenderHelper.setDayNightTextColor(
                context,
                rv,
                TODO_TITLE_IDS[rowIndex],
                R.color.widget_text_primary
            )

            rv.setTextViewText(TODO_META_IDS[rowIndex], display.metaText)
            WidgetRenderHelper.setDayNightTextColor(
                context,
                rv,
                TODO_META_IDS[rowIndex],
                if (display.overdueDays > 0) R.color.widget_text_statutory else R.color.widget_text_secondary
            )

            rv.setOnClickPendingIntent(
                TODO_CHECK_IDS[rowIndex],
                TodoWidgetActionReceiver.buildTogglePendingIntent(
                    context = context,
                    appWidgetId = appWidgetId,
                    rowIndex = rowIndex,
                    todoId = display.item.id,
                    targetDate = display.targetDate
                )
            )
            rv.setOnClickPendingIntent(
                TODO_TITLE_IDS[rowIndex],
                WidgetRenderHelper.openMainIntent(
                    context = context,
                    requestCode = REQ_TODO_OPEN_BASE + appWidgetId * 4 + rowIndex,
                    tab = MainActivity.TAB_TODO
                )
            )
        }
    }

    private fun actionPendingIntent(
        context: Context,
        action: String,
        appWidgetId: Int,
        reqCode: Int
    ): PendingIntent {
        val intent = Intent(context, WidgetMonthLargeProvider::class.java).apply {
            this.action = action
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
        }
        return PendingIntent.getBroadcast(
            context,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}


}
