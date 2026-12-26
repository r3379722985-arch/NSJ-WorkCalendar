package com.nsj.workcalendar.guard.alarm

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.nsj.workcalendar.guard.data.CalendarRepository
import com.nsj.workcalendar.guard.data.WorkAlarm
import com.nsj.workcalendar.guard.ui.MainActivity
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

object WorkAlarmScheduler {

    const val ACTION_WORK_ALARM_RING = "com.nsj.workcalendar.guard.WORK_ALARM_RING"
    const val ACTION_MIDNIGHT_REFRESH = "com.nsj.workcalendar.guard.WORK_MIDNIGHT_REFRESH"
    const val EXTRA_ALARM_ID = "extra_work_alarm_id"
    const val EXTRA_ALARM_LABEL = "extra_work_alarm_label"
    const val EXTRA_ALARM_VIBRATE = "extra_work_alarm_vibrate"
    const val EXTRA_ALARM_FADE_IN = "extra_work_alarm_fade_in"
    const val EXTRA_ALARM_RINGTONE_URI = "extra_work_alarm_ringtone_uri"
    const val EXTRA_IS_SNOOZE = "extra_work_is_snooze"

    private const val SNOOZE_ID_OFFSET = 30000
    private const val SHOW_INTENT_OFFSET = 50000
    private const val MIDNIGHT_REQUEST_CODE = 99001

    fun canScheduleExact(context: Context): Boolean {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            am.canScheduleExactAlarms()
        } else {
            true
        }
    }

    fun canUseFullScreenIntent(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.canUseFullScreenIntent()
        } else {
            true
        }
    }

    fun rescheduleAll(context: Context) {
        val repo = CalendarRepository(context)
        repo.getAlarms().forEach { alarm ->
            if (alarm.enabled) {
                scheduleNextForAlarm(context, repo, alarm)
            } else {
                cancelAlarm(context, alarm.id)
            }
        }
        scheduleMidnightRefresh(context)
    }

    fun scheduleNextForAlarm(
        context: Context,
        repo: CalendarRepository,
        alarm: WorkAlarm,
        fromTime: LocalDateTime = LocalDateTime.now()
    ): LocalDateTime? {
        val nextDt = repo.findNextTriggerDateTime(alarm, fromTime)
        if (nextDt == null) {
            cancelAlarm(context, alarm.id)
            return null
        }
        val triggerMillis = nextDt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val ringPi = buildRingPendingIntent(
            context = context,
            requestCode = alarm.id,
            baseAlarmId = alarm.id,
            label = alarm.label,
            vibrate = alarm.vibrate,
            fadeIn = alarm.fadeIn,
            ringtoneUri = alarm.ringtoneUri,
            isSnooze = false
        )
        val showPi = PendingIntent.getActivity(
            context,
            alarm.id + SHOW_INTENT_OFFSET,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        scheduleExactOrFallback(context, am, triggerMillis, showPi, ringPi)
        return nextDt
    }

    fun scheduleSnooze(
        context: Context,
        alarmId: Int,
        label: String,
        vibrate: Boolean,
        fadeIn: Boolean = true,
        ringtoneUri: String = "",
        minutes: Int = 5
    ) {
        val cleanBaseId = if (alarmId >= SNOOZE_ID_OFFSET) alarmId % SNOOZE_ID_OFFSET else alarmId
        val cleanLabel = label.removeSuffix(" (小睡)").trim().ifBlank { "工作日闹钟" }
        val snoozeReqCode = if (cleanBaseId >= 0) cleanBaseId + SNOOZE_ID_OFFSET else 30999
        val triggerMillis = System.currentTimeMillis() + minutes * 60_000L
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val ringPi = buildRingPendingIntent(
            context = context,
            requestCode = snoozeReqCode,
            baseAlarmId = cleanBaseId,
            label = "$cleanLabel (小睡)",
            vibrate = vibrate,
            fadeIn = fadeIn,
            ringtoneUri = ringtoneUri,
            isSnooze = true
        )
        val showPi = PendingIntent.getActivity(
            context,
            SHOW_INTENT_OFFSET + snoozeReqCode,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        scheduleExactOrFallback(context, am, triggerMillis, showPi, ringPi)
    }

    fun cancelAlarm(context: Context, alarmId: Int) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        cancelByRequestCode(context, am, alarmId)
        cancelByRequestCode(context, am, alarmId + SNOOZE_ID_OFFSET)
    }

    private fun cancelByRequestCode(context: Context, am: AlarmManager, requestCode: Int) {
        val intent = Intent(context, WorkAlarmReceiver::class.java).apply {
            action = ACTION_WORK_ALARM_RING
        }
        val pi = PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (pi != null) {
            am.cancel(pi)
            pi.cancel()
        }
    }

    private fun scheduleExactOrFallback(
        context: Context,
        am: AlarmManager,
        triggerMillis: Long,
        showPi: PendingIntent,
        ringPi: PendingIntent
    ) {
        try {
            if (canScheduleExact(context)) {
                val clockInfo = AlarmManager.AlarmClockInfo(triggerMillis, showPi)
                am.setAlarmClock(clockInfo, ringPi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMillis, ringPi)
            }
        } catch (_: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMillis, ringPi)
        }
    }

    fun scheduleMidnightRefresh(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val nextMidnight = LocalDate.now().plusDays(1).atTime(0, 1)
        val triggerMillis = nextMidnight.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val intent = Intent(context, WorkAlarmReceiver::class.java).apply {
            action = ACTION_MIDNIGHT_REFRESH
        }
        val pi = PendingIntent.getBroadcast(
            context,
            MIDNIGHT_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        am.setAndAllowWhileIdle(AlarmManager.RTC, triggerMillis, pi)
    }

    private fun buildRingPendingIntent(
        context: Context,
        requestCode: Int,
        baseAlarmId: Int,
        label: String,
        vibrate: Boolean,
        fadeIn: Boolean,
        ringtoneUri: String,
        isSnooze: Boolean
    ): PendingIntent {
        val intent = Intent(context, WorkAlarmReceiver::class.java).apply {
            action = ACTION_WORK_ALARM_RING
            putExtra(EXTRA_ALARM_ID, baseAlarmId)
            putExtra(EXTRA_ALARM_LABEL, label)
            putExtra(EXTRA_ALARM_VIBRATE, vibrate)
            putExtra(EXTRA_ALARM_FADE_IN, fadeIn)
            putExtra(EXTRA_ALARM_RINGTONE_URI, ringtoneUri)
            putExtra(EXTRA_IS_SNOOZE, isSnooze)
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
