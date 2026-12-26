package com.nsj.workcalendar.guard.guard

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.nsj.workcalendar.guard.ui.MainActivity
import java.util.Calendar

class GuardAlarmReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_GUARD_ALARM_RING = "com.nsj.workcalendar.guard.GUARD_ALARM_RING"
        const val ACTION_EVE_CHECK = "com.nsj.workcalendar.guard.EVE_CHECK"
        const val EXTRA_PERIOD = "extra_guard_period"
        const val EXTRA_IS_SNOOZE = "extra_guard_is_snooze"
        const val EXTRA_IS_OVERTIME_DEFER = "extra_guard_is_overtime_defer"

        private const val LEGACY_ACTION_PRE_REMINDER = "com.nsj.workcalendar.guard.GUARD_PRE_REMINDER"
        private const val REQ_MORNING = 62001
        private const val REQ_EVENING = 62002
        private const val REQ_SNOOZE = 62003
        private const val REQ_SHOW_INTENT = 62004
        private const val LEGACY_REQ_PRE_MORNING = 62005
        private const val LEGACY_REQ_PRE_EVENING = 62006
        private const val REQ_EVE_CHECK = 62007
        const val REQ_OVERTIME_DEFER = 62008
        private const val LEGACY_PRE_NOTIF_MORNING_ID = 2101
        private const val LEGACY_PRE_NOTIF_EVENING_ID = 2102

        fun scheduleAllAlarms(context: Context, minLeadMs: Long = 1000L) {
            // 清理旧版本遗留的轻提醒闹钟与通知
            cancelAlarm(context, LEGACY_REQ_PRE_MORNING, LEGACY_ACTION_PRE_REMINDER)
            cancelAlarm(context, LEGACY_REQ_PRE_EVENING, LEGACY_ACTION_PRE_REMINDER)
            try {
                val nm = context.getSystemService(NotificationManager::class.java)
                nm.cancel(LEGACY_PRE_NOTIF_MORNING_ID)
                nm.cancel(LEGACY_PRE_NOTIF_EVENING_ID)
            } catch (_: Exception) {
            }

            val deferUntil = ClockStateStore.getOvertimeDeferUntil(context)
            if (deferUntil > System.currentTimeMillis() + 5_000L) {
                scheduleOvertimeDefer(context, deferUntil)
            }
            // 每晚 20:00：补班预告 + 守护自检
            scheduleDaily(context, REQ_EVE_CHECK, ACTION_EVE_CHECK, 20, 0, "eve", minLeadMs)

            val (mH, mM) = ClockStateStore.getMorningAlarm(context)
            scheduleDaily(context, REQ_MORNING, ACTION_GUARD_ALARM_RING, mH, mM, "morning", minLeadMs)

            if (ClockStateStore.isEveningEnabled(context)) {
                val (eH, eM) = ClockStateStore.getEveningAlarm(context)
                scheduleDaily(context, REQ_EVENING, ACTION_GUARD_ALARM_RING, eH, eM, "evening", minLeadMs)
            } else {
                cancelAlarm(context, REQ_EVENING, ACTION_GUARD_ALARM_RING)
            }
        }

        fun scheduleSnooze(context: Context, period: String, delayMinutes: Int = 5) {
            val triggerAt = System.currentTimeMillis() + delayMinutes * 60_000L
            val intent = Intent(context, GuardAlarmReceiver::class.java).apply {
                action = ACTION_GUARD_ALARM_RING
                putExtra(EXTRA_PERIOD, period)
                putExtra(EXTRA_IS_SNOOZE, true)
            }
            val pi = PendingIntent.getBroadcast(
                context,
                REQ_SNOOZE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            setExactSafe(context, triggerAt, pi)
        }

        fun cancelSnooze(context: Context) {
            cancelAlarm(context, REQ_SNOOZE, ACTION_GUARD_ALARM_RING)
        }

        /** 独立请求码安排“今天加班”推后提醒，绝不与贪睡 REQ_SNOOZE 冲突 */
        fun scheduleOvertimeDefer(context: Context, triggerAtMs: Long) {
            ClockStateStore.setOvertimeDeferUntil(context, triggerAtMs)
            val intent = Intent(context, GuardAlarmReceiver::class.java).apply {
                action = ACTION_GUARD_ALARM_RING
                putExtra(EXTRA_PERIOD, "evening")
                putExtra(EXTRA_IS_SNOOZE, true)
                putExtra(EXTRA_IS_OVERTIME_DEFER, true)
            }
            val pi = PendingIntent.getBroadcast(
                context,
                REQ_OVERTIME_DEFER,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            setExactSafe(context, triggerAtMs, pi)
        }

        fun cancelOvertimeDefer(context: Context) {
            ClockStateStore.clearOvertimeDefer(context)
            cancelAlarm(context, REQ_OVERTIME_DEFER, ACTION_GUARD_ALARM_RING)
        }

        private fun scheduleDaily(
            context: Context,
            reqCode: Int,
            action: String,
            hour: Int,
            minute: Int,
            period: String,
            minLeadMs: Long
        ) {
            val cal = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, hour)
                set(Calendar.MINUTE, minute)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                if (timeInMillis <= System.currentTimeMillis() + minLeadMs) {
                    add(Calendar.DAY_OF_YEAR, 1)
                }
            }
            val intent = Intent(context, GuardAlarmReceiver::class.java).apply {
                this.action = action
                putExtra(EXTRA_PERIOD, period)
                putExtra(EXTRA_IS_SNOOZE, false)
            }
            val pi = PendingIntent.getBroadcast(
                context,
                reqCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            if (action == ACTION_GUARD_ALARM_RING) {
                setExactSafe(context, cal.timeInMillis, pi)
            } else {
                setGentleExactOrFallback(context, cal.timeInMillis, pi)
            }
        }

        private fun cancelAlarm(context: Context, reqCode: Int, action: String) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val intent = Intent(context, GuardAlarmReceiver::class.java).apply {
                this.action = action
            }
            val pi = PendingIntent.getBroadcast(
                context,
                reqCode,
                intent,
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            if (pi != null) {
                am.cancel(pi)
                pi.cancel()
            }
        }

        private fun setExactSafe(context: Context, triggerAtMs: Long, pi: PendingIntent) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                am.canScheduleExactAlarms()
            } else {
                true
            }
            try {
                if (canExact) {
                    val showIntent = PendingIntent.getActivity(
                        context,
                        REQ_SHOW_INTENT,
                        Intent(context, MainActivity::class.java).apply {
                            putExtra(MainActivity.EXTRA_OPEN_TAB, MainActivity.TAB_GUARD)
                        },
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    am.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAtMs, showIntent), pi)
                } else {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
                }
            } catch (_: SecurityException) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
            }
        }

        private fun setGentleExactOrFallback(context: Context, triggerAtMs: Long, pi: PendingIntent) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                am.canScheduleExactAlarms()
            } else {
                true
            }
            try {
                if (canExact) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
                } else {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
                }
            } catch (_: SecurityException) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: ACTION_GUARD_ALARM_RING
        if (action == LEGACY_ACTION_PRE_REMINDER) return
        val period = intent?.getStringExtra(EXTRA_PERIOD) ?: "morning"

        if (action == ACTION_EVE_CHECK) {
            scheduleAllAlarms(context, 60_000L)
            val tomorrow = java.time.LocalDate.now().plusDays(1)
            // 周末却要上班 = 补班
            if (tomorrow.dayOfWeek.value >= 6 && WorkdayResolver.resolve(context, tomorrow).isWorkday) {
                val day = if (tomorrow.dayOfWeek.value == 6) "周六" else "周日"
                GuardHealth.notify(context, 2202, "明天${day}要上班", "${tomorrow.monthValue}月${tomorrow.dayOfMonth}日补班，记得打卡")
            }
            GuardHealth.notifyIfBroken(context)
            return
        }

        val until = ClockStateStore.getOvertimeDeferUntil(context)
        if (period == "evening" && System.currentTimeMillis() < until - 90_000L) {
            scheduleAllAlarms(context, 60_000L)
            return
        }

        val isSnooze = intent?.getBooleanExtra(EXTRA_IS_SNOOZE, false) ?: false
        val isOvertimeDefer = intent?.getBooleanExtra(EXTRA_IS_OVERTIME_DEFER, false) ?: false

        if (!isSnooze && (period == "morning" || period == "evening")) {
            scheduleAllAlarms(context, 60_000L)
        }

        if (period != "test") {
            // 加班推后跨午夜到次日凌晨（如周五晚推后到周六凌晨1点）仍应正常提醒
            if (!isOvertimeDefer && ClockStateStore.isWorkdaysOnly(context) && !ClockStateStore.isWorkdayToday(context)) {
                return
            }
            // 使用情况主模式：响铃前立即查询一次系统使用记录，窗口内打开过 i人事 则自动标记并静音跳过
            if (ClockStateStore.isUsageStatsMode(context)) {
                UsageStatsChecker.syncTodayStatus(context, saveLog = true)
            }
            if (isOvertimeDefer) {
                ClockStateStore.clearOvertimeDefer(context)
            }
            if (period == "morning" && ClockStateStore.isMorningDoneToday(context)) {
                return
            }
            if (period == "evening" && (!ClockStateStore.isEveningEnabled(context) || ClockStateStore.isEveningDoneToday(context))) {
                return
            }
        } else if (isOvertimeDefer) {
            ClockStateStore.clearOvertimeDefer(context)
        }

        GuardAlarmService.startAlarm(context, period)
    }
}
