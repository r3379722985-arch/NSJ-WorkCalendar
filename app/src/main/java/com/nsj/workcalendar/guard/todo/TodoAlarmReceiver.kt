package com.nsj.workcalendar.guard.todo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.nsj.workcalendar.guard.alarm.WorkAlarmRingService
import com.nsj.workcalendar.guard.alarm.WorkAlarmScheduler
import com.nsj.workcalendar.guard.widget.WidgetUpdater
import java.util.concurrent.Executors

/**
 * 待办应用内强提醒广播接收器（纯离线，不新增常驻后台服务）。
 *
 * 触发流程：
 * 1. 通过 goAsync() 切至单线程后台执行，避免阻塞主线程；
 * 2. 二次防线核验：实时读取 TodoMemoStore 最新条目，若已划掉、删除、归档或取消强提醒，
 *    直接静默退出并调用 TodoAlarmScheduler.rescheduleAll 清理，绝不响铃；
 * 3. 核验通过后拉起 WorkAlarmRingService 进入待办全屏亮屏响铃模式，并衔接下一次循环提醒。
 */
class TodoAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != TodoAlarmScheduler.ACTION_TODO_ALARM_RING) return

        val todoId = intent.getStringExtra(TodoAlarmScheduler.EXTRA_TODO_ID)?.trim().orEmpty()
        if (todoId.isEmpty()) return

        val occurrenceDateIso = intent.getStringExtra(TodoAlarmScheduler.EXTRA_OCCURRENCE_DATE)?.trim().orEmpty()
        val fallbackTitle = intent.getStringExtra(TodoAlarmScheduler.EXTRA_TODO_TITLE)?.trim().orEmpty()
        val fallbackDetail = intent.getStringExtra(TodoAlarmScheduler.EXTRA_TODO_DETAIL)?.trim().orEmpty()
        val isSnooze = intent.getBooleanExtra(TodoAlarmScheduler.EXTRA_IS_SNOOZE, false)

        val appContext = context.applicationContext ?: context
        val pendingResult = goAsync()
        workerExecutor.execute {
            try {
                val store = TodoMemoStore.getInstance(appContext)
                val latestItem = store.getById(todoId)

                // 二次防线核验：已划掉、删除、归档、改便签或改非强提醒时绝不响铃
                if (!TodoAlarmPlanner.isAlarmStillValidForTrigger(latestItem, occurrenceDateIso)) {
                    TodoAlarmScheduler.rescheduleAll(appContext)
                    return@execute
                }

                val validItem = latestItem!!
                val displayTitle = if (isSnooze && fallbackTitle.isNotEmpty()) {
                    fallbackTitle
                } else {
                    validItem.title.trim().ifEmpty { fallbackTitle.ifEmpty { "待办提醒" } }
                }
                val displayDetail = fallbackDetail.ifBlank {
                    TodoAlarmPlanner.buildDetailText(validItem, occurrenceDateIso)
                }
                val alarmId = TodoAlarmScheduler.computeRequestCode(todoId)

                val svcIntent = Intent(appContext, WorkAlarmRingService::class.java).apply {
                    action = WorkAlarmRingService.ACTION_START_RING
                    putExtra(WorkAlarmScheduler.EXTRA_ALARM_ID, alarmId)
                    putExtra(WorkAlarmScheduler.EXTRA_ALARM_LABEL, displayTitle)
                    putExtra(WorkAlarmScheduler.EXTRA_ALARM_VIBRATE, true)
                    putExtra(WorkAlarmScheduler.EXTRA_ALARM_FADE_IN, true)
                    putExtra(WorkAlarmScheduler.EXTRA_ALARM_RINGTONE_URI, "")
                    putExtra(WorkAlarmRingService.EXTRA_IS_TODO_ALARM, true)
                    putExtra(WorkAlarmRingService.EXTRA_TODO_ID, todoId)
                    putExtra(WorkAlarmRingService.EXTRA_TODO_OCCURRENCE_DATE, occurrenceDateIso)
                    putExtra(WorkAlarmRingService.EXTRA_ALARM_SUBTITLE, displayDetail)
                }
                try {
                    appContext.startForegroundService(svcIntent)
                } catch (_: Exception) {
                    WorkAlarmRingService.postFallbackNotification(
                        context = appContext,
                        alarmId = alarmId,
                        label = displayTitle,
                        isTodoAlarm = true,
                        todoId = todoId,
                        todoOccurrenceDateIso = occurrenceDateIso,
                        subtitle = displayDetail
                    )
                }

                // 衔接下一次提醒：排除刚触发的这次发生，防止系统时钟略提前导致重复响铃
                val excluded = if (!isSnooze && occurrenceDateIso.isNotEmpty()) {
                    todoId to occurrenceDateIso
                } else {
                    null
                }
                TodoAlarmScheduler.rescheduleAll(
                    context = appContext,
                    excludeTriggeredOccurrence = excluded
                )
                WidgetUpdater.updateAll(appContext)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private val workerExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "nsj-todo-alarm-receiver").apply { isDaemon = true }
        }
    }
}
