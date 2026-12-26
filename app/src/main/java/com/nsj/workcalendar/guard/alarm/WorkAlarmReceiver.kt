package com.nsj.workcalendar.guard.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.nsj.workcalendar.guard.data.CalendarRepository
import com.nsj.workcalendar.guard.guard.GuardAlarmReceiver
import com.nsj.workcalendar.guard.widget.WidgetUpdater
import java.time.LocalDateTime

class WorkAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            WorkAlarmScheduler.ACTION_MIDNIGHT_REFRESH -> {
                WorkAlarmScheduler.rescheduleAll(context)
                GuardAlarmReceiver.scheduleAllAlarms(context)
                WidgetUpdater.updateAll(context)
            }

            WorkAlarmScheduler.ACTION_WORK_ALARM_RING -> {
                val alarmId = intent.getIntExtra(WorkAlarmScheduler.EXTRA_ALARM_ID, -1)
                val label = intent.getStringExtra(WorkAlarmScheduler.EXTRA_ALARM_LABEL) ?: "工作日闹钟"
                val vibrate = intent.getBooleanExtra(WorkAlarmScheduler.EXTRA_ALARM_VIBRATE, true)
                val fadeIn = intent.getBooleanExtra(WorkAlarmScheduler.EXTRA_ALARM_FADE_IN, true)
                val ringtoneUri = intent.getStringExtra(WorkAlarmScheduler.EXTRA_ALARM_RINGTONE_URI).orEmpty()
                val isSnooze = intent.getBooleanExtra(WorkAlarmScheduler.EXTRA_IS_SNOOZE, false)

                if (!isSnooze && alarmId > 0) {
                    val repo = CalendarRepository(context)
                    val alarm = repo.getAlarms().firstOrNull { it.id == alarmId }
                    if (alarm != null && alarm.enabled) {
                        WorkAlarmScheduler.scheduleNextForAlarm(
                            context = context,
                            repo = repo,
                            alarm = alarm,
                            fromTime = LocalDateTime.now().plusMinutes(1)
                        )
                    }
                }

                val svcIntent = Intent(context, WorkAlarmRingService::class.java).apply {
                    action = WorkAlarmRingService.ACTION_START_RING
                    putExtra(WorkAlarmScheduler.EXTRA_ALARM_ID, alarmId)
                    putExtra(WorkAlarmScheduler.EXTRA_ALARM_LABEL, label)
                    putExtra(WorkAlarmScheduler.EXTRA_ALARM_VIBRATE, vibrate)
                    putExtra(WorkAlarmScheduler.EXTRA_ALARM_FADE_IN, fadeIn)
                    putExtra(WorkAlarmScheduler.EXTRA_ALARM_RINGTONE_URI, ringtoneUri)
                }
                try {
                    context.startForegroundService(svcIntent)
                } catch (_: Exception) {
                    WorkAlarmRingService.postFallbackNotification(context, alarmId, label)
                }
                WidgetUpdater.updateAll(context)
            }
        }
    }
}
