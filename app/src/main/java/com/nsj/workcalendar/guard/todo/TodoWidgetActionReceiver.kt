package com.nsj.workcalendar.guard.todo

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.nsj.workcalendar.guard.widget.WidgetUpdater
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit
import java.util.concurrent.Executors

/**
 * 桌面小组件待办一键勾选广播接收器（纯离线，不启动后台服务）。
 *
 * 收到 ACTION_TOGGLE_TODO 后通过 goAsync() 切至单线程后台执行：
 * 1. 精准解析 todoId、targetDate、appWidgetId；
 * 2. 统一走 TodoMemoStore.toggleCompleted 原子落盘（区分一次性与周期性任务）；
 * 3. 立即调用 TodoAlarmScheduler.rescheduleAll(appContext)，确保划掉后闹钟必取消、取消勾选后必恢复；
 * 4. 调用 WidgetUpdater.updateAll(appContext) 同步刷新全部桌面小组件；
 * 5. 发送限定本包名的 ACTION_TODO_DATA_CHANGED 通知主界面同步，并在 finally 中结束 PendingResult。
 */
class TodoWidgetActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_TOGGLE_TODO) return

        val todoId = intent.getStringExtra(EXTRA_TODO_ID)?.trim().orEmpty()
        if (todoId.isEmpty()) return

        val targetDate = intent.getStringExtra(EXTRA_TARGET_DATE)?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { raw ->
                try {
                    LocalDate.parse(raw)
                } catch (_: DateTimeParseException) {
                    null
                }
            } ?: LocalDate.now()

        val appWidgetId = intent.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID
        )

        val appContext = context.applicationContext ?: context
        val pendingResult = goAsync()
        workerExecutor.execute {
            try {
                val store = TodoMemoStore.getInstance(appContext)
                store.toggleCompleted(id = todoId, onDate = targetDate)

                // 划掉或取消勾选后立即重排待办应用内闹钟，彻底消除幽灵闹钟
                TodoAlarmScheduler.rescheduleAll(appContext)

                WidgetUpdater.updateAll(appContext)

                val notifyIntent = Intent(ACTION_TODO_DATA_CHANGED).apply {
                    setPackage(appContext.packageName)
                    putExtra(EXTRA_TODO_ID, todoId)
                    putExtra(EXTRA_TARGET_DATE, targetDate.toString())
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                }
                appContext.sendBroadcast(notifyIntent)
            } finally {
                pendingResult.finish()
            }
        }
    }

    /**
     * 供月历小组件渲染的精简待办投影模型。
     */
    data class WidgetTodoDisplay(
        val item: TodoMemoItem,
        val targetDate: LocalDate,
        val overdueDays: Int,
        val metaText: String,
        val isUrgent: Boolean
    )

    companion object {
        const val ACTION_TOGGLE_TODO = "com.nsj.workcalendar.guard.ACTION_WIDGET_TOGGLE_TODO"
        const val ACTION_TODO_DATA_CHANGED = "com.nsj.workcalendar.guard.ACTION_TODO_DATA_CHANGED"
        const val EXTRA_TODO_ID = "extra_todo_id"
        const val EXTRA_TARGET_DATE = "extra_target_date"
        const val EXTRA_ROW_INDEX = "extra_row_index"

        private const val REQUEST_CODE_BASE = 0x100000
        private const val UPCOMING_LOOKAHEAD_DAYS = 14L

        private val workerExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "nsj-todo-widget-action").apply { isDaemon = true }
        }

        /**
         * 由 appWidgetId、行索引与 todoId 组合计算唯一 requestCode，
         * 避免多实例桌面小组件 PendingIntent 互相覆盖。
         */
        fun computeToggleRequestCode(
            appWidgetId: Int,
            rowIndex: Int,
            todoId: String
        ): Int {
            var hash = 17
            hash = 31 * hash + appWidgetId
            hash = 31 * hash + rowIndex
            hash = 31 * hash + todoId.hashCode()
            return REQUEST_CODE_BASE + (hash and 0x1FFFFFFF)
        }

        /**
         * 构建桌面小组件一键勾选 PendingIntent（严格 FLAG_UPDATE_CURRENT | FLAG_IMMUTABLE）。
         */
        fun buildTogglePendingIntent(
            context: Context,
            appWidgetId: Int,
            rowIndex: Int,
            todoId: String,
            targetDate: LocalDate
        ): PendingIntent {
            val intent = Intent(context, TodoWidgetActionReceiver::class.java).apply {
                action = ACTION_TOGGLE_TODO
                putExtra(EXTRA_TODO_ID, todoId)
                putExtra(EXTRA_TARGET_DATE, targetDate.toString())
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                putExtra(EXTRA_ROW_INDEX, rowIndex)
            }
            val requestCode = computeToggleRequestCode(appWidgetId, rowIndex, todoId)
            return PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        /**
         * 选取小组件展示的今日或近期高优待办（最多 maxCount 条）：
         * 1. 优先今日未完成（逾期 > 重要标签 > 置顶 > 早时间）；
         * 2. 不足时顺延检索未来 14 天内的近期未完成待办；
         * 3. 仍不足时补充未完成的置顶便签。
         */
        fun selectWidgetTodos(
            items: List<TodoMemoItem>,
            today: LocalDate,
            isWorkday: (LocalDate) -> Boolean,
            maxCount: Int
        ): List<WidgetTodoDisplay> {
            if (maxCount <= 0 || items.isEmpty()) return emptyList()

            val active = items.filter { !it.archived }
            if (active.isEmpty()) return emptyList()

            val picked = ArrayList<WidgetTodoDisplay>(maxCount)
            val seenIds = HashSet<String>()

            // 1. 今日待办（含一次性逾期滚存）
            val todayPending = TodoRecurrenceEngine.buildDailyEntries(
                items = active,
                queryDate = today,
                isWorkday = isWorkday,
                today = today
            ).filter { !it.isCompleted }
                .sortedWith(
                    compareByDescending<TodoRecurrenceEngine.DailyTodoEntry> { it.overdueDays > 0 }
                        .thenByDescending { it.overdueDays }
                        .thenByDescending { it.item.tag == TodoTag.IMPORTANT }
                        .thenByDescending { it.item.pinned }
                        .thenBy { it.item.dueHour ?: 24 }
                        .thenBy { it.item.dueMinute ?: 60 }
                        .thenByDescending { it.item.createdAtEpochMs }
                )

            for (entry in todayPending) {
                if (picked.size >= maxCount) break
                if (seenIds.add(entry.item.id)) {
                    picked.add(
                        WidgetTodoDisplay(
                            item = entry.item,
                            targetDate = today,
                            overdueDays = entry.overdueDays,
                            metaText = formatMetaText(entry.item, today, today, entry.overdueDays),
                            isUrgent = entry.overdueDays > 0 || entry.item.tag == TodoTag.IMPORTANT
                        )
                    )
                }
            }

            // 2. 近期未来 14 天待办
            if (picked.size < maxCount) {
                for (offset in 1L..UPCOMING_LOOKAHEAD_DAYS) {
                    if (picked.size >= maxCount) break
                    val date = today.plusDays(offset)
                    val upcoming = active
                        .filter {
                            it.type == TodoItemType.TIMED_TODO &&
                                it.id !in seenIds &&
                                TodoRecurrenceEngine.occursOn(it, date, isWorkday) &&
                                !it.isCompletedOn(date)
                        }
                        .sortedWith(
                            compareByDescending<TodoMemoItem> { it.tag == TodoTag.IMPORTANT }
                                .thenByDescending { it.pinned }
                                .thenBy { it.dueHour ?: 24 }
                                .thenBy { it.dueMinute ?: 60 }
                                .thenByDescending { it.createdAtEpochMs }
                        )

                    for (item in upcoming) {
                        if (picked.size >= maxCount) break
                        if (seenIds.add(item.id)) {
                            picked.add(
                                WidgetTodoDisplay(
                                    item = item,
                                    targetDate = date,
                                    overdueDays = 0,
                                    metaText = formatMetaText(item, date, today, 0),
                                    isUrgent = item.tag == TodoTag.IMPORTANT
                                )
                            )
                        }
                    }
                }
            }

            // 3. 未完成置顶便签兜底
            if (picked.size < maxCount) {
                val pinnedNotes = active
                    .filter { it.type == TodoItemType.PINNED_NOTE && !it.completed && it.id !in seenIds }
                    .sortedWith(
                        compareByDescending<TodoMemoItem> { it.tag == TodoTag.IMPORTANT }
                            .thenByDescending { it.pinned }
                            .thenByDescending { it.updatedAtEpochMs }
                    )
                for (note in pinnedNotes) {
                    if (picked.size >= maxCount) break
                    if (seenIds.add(note.id)) {
                        picked.add(
                            WidgetTodoDisplay(
                                item = note,
                                targetDate = today,
                                overdueDays = 0,
                                metaText = "便签",
                                isUrgent = note.tag == TodoTag.IMPORTANT
                            )
                        )
                    }
                }
            }

            return picked
        }

        private fun formatMetaText(
            item: TodoMemoItem,
            targetDate: LocalDate,
            today: LocalDate,
            overdueDays: Int
        ): String {
            if (overdueDays > 0) return "逾${overdueDays}天"
            val timeStr = item.formatDueTime()
            val diff = ChronoUnit.DAYS.between(today, targetDate)
            return when (diff) {
                0L -> if (timeStr.isNotEmpty()) timeStr else "今天"
                1L -> if (timeStr.isNotEmpty()) "明 $timeStr" else "明天"
                2L -> "后天"
                else -> "${targetDate.monthValue}/${targetDate.dayOfMonth}"
            }
        }
    }
}
