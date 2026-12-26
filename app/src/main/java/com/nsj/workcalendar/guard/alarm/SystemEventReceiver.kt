package com.nsj.workcalendar.guard.alarm

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.nsj.workcalendar.guard.guard.GuardAlarmReceiver
import com.nsj.workcalendar.guard.guard.MonitorService
import com.nsj.workcalendar.guard.todo.TodoAlarmScheduler
import com.nsj.workcalendar.guard.todo.TodoMemoStore
import com.nsj.workcalendar.guard.todo.TodoWidgetActionReceiver
import com.nsj.workcalendar.guard.widget.WidgetUpdater
import java.time.LocalDate
import java.util.concurrent.Executors

/**
 * 系统事件广播接收器（开机/更新/时间变更/时区变更/跨天/精确闹钟权限变化）。
 * 使用 goAsync() 离主线程执行待办跨天同步与 30 天自动归档、待办强提醒重排、
 * 工作日与打卡守护闹钟重调度以及小组件刷新，不引入任何新的后台常驻服务。
 */
class SystemEventReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val supported = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_DATE_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
        )
        if (action !in supported) return

        val appContext = context.applicationContext ?: context
        val pendingResult = goAsync()
        workerExecutor.execute {
            try {
                // 跨天重置周期性待办状态并执行 30 天自动归档
                val syncResult = TodoMemoStore.getInstance(appContext).syncForNewDay(LocalDate.now())
                if (syncResult.changed) {
                    val notifyIntent = Intent(TodoWidgetActionReceiver.ACTION_TODO_DATA_CHANGED).apply {
                        setPackage(appContext.packageName)
                    }
                    appContext.sendBroadcast(notifyIntent)
                }

                // 同步重排待办应用内强提醒闹钟、工作日闹钟与打卡守护闹钟
                TodoAlarmScheduler.rescheduleAll(appContext)
                WorkAlarmScheduler.rescheduleAll(appContext)
                GuardAlarmReceiver.scheduleAllAlarms(appContext)
                if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
                    MonitorService.ensureRunning(appContext)
                }
                WidgetUpdater.updateAll(appContext)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private val workerExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "nsj-system-event").apply { isDaemon = true }
        }
    }
}
