package com.nsj.workcalendar.guard.todo

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import java.util.Calendar
import java.util.Locale

/**
 * 强提醒系统闹钟工具（严格调用安卓系统闹钟 AlarmClock.ACTION_SET_ALARM，绝不自建后台闹钟服务）。
 */
object TodoSystemAlarmHelper {

    data class AlarmSchedule(
        val dueDateTime: LocalDateTime,
        val triggerDateTime: LocalDateTime,
        val leadTime: ReminderLeadTime,
        val alarmHour: Int,
        val alarmMinute: Int,
        val crossedMidnight: Boolean,
        val dayShift: Int,
        val alarmLabel: String,
        val userHint: String
    ) {
        fun formatTriggerTime(): String =
            String.format(Locale.US, "%02d:%02d", alarmHour, alarmMinute)

        fun formatTriggerDateTime(): String =
            "${triggerDateTime.toLocalDate()} ${formatTriggerTime()}"
    }

    data class AlarmLaunchResult(
        val launched: Boolean,
        val resolvedByPackageManager: Boolean,
        val schedule: AlarmSchedule?,
        val message: String
    )

    /**
     * 纯函数换算「准点 / 提前 30 分钟 / 提前 1 天」后的系统闹钟触发时间（完整处理跨零点、跨月、跨年、闰年）。
     */
    fun computeAlarmSchedule(
        dueDate: LocalDate,
        dueHour: Int,
        dueMinute: Int,
        leadTime: ReminderLeadTime,
        title: String
    ): AlarmSchedule {
        val safeHour = dueHour.coerceIn(0, 23)
        val safeMinute = dueMinute.coerceIn(0, 59)
        val dueDateTime = LocalDateTime.of(dueDate, LocalTime.of(safeHour, safeMinute))

        val triggerDateTime = when (leadTime) {
            ReminderLeadTime.ON_TIME -> dueDateTime
            ReminderLeadTime.BEFORE_30_MIN -> dueDateTime.minusMinutes(30)
            ReminderLeadTime.BEFORE_1_DAY -> dueDateTime.minusDays(1)
        }

        val triggerDate = triggerDateTime.toLocalDate()
        val dayShift = ChronoUnit.DAYS.between(dueDate, triggerDate).toInt()
        val crossedMidnight = dayShift != 0
        val cleanTitle = title.trim().ifEmpty { "待办提醒" }
        val triggerTimeText = String.format(Locale.US, "%02d:%02d", triggerDateTime.hour, triggerDateTime.minute)

        val alarmLabel = when {
            leadTime == ReminderLeadTime.BEFORE_1_DAY ->
                "$cleanTitle（${dueDate} 提前1天）"
            leadTime == ReminderLeadTime.BEFORE_30_MIN && crossedMidnight ->
                "$cleanTitle（${triggerDate} 跨零点提前30分）"
            leadTime == ReminderLeadTime.BEFORE_30_MIN ->
                "$cleanTitle（提前30分）"
            else ->
                "$cleanTitle（${dueDate}）"
        }

        val userHint = when {
            leadTime == ReminderLeadTime.BEFORE_1_DAY ->
                "已按提前 1 天换算为 $triggerDate $triggerTimeText，请在系统闹钟页面确认日期与保存"
            leadTime == ReminderLeadTime.BEFORE_30_MIN && crossedMidnight ->
                "提前 30 分钟已跨零点调整至前一天（$triggerDate $triggerTimeText），请在系统闹钟中确认日期"
            leadTime == ReminderLeadTime.BEFORE_30_MIN ->
                "已按提前 30 分钟换算为 $triggerDate $triggerTimeText"
            else ->
                "已为您打开系统闹钟（准点 $triggerDate $triggerTimeText）"
        }

        return AlarmSchedule(
            dueDateTime = dueDateTime,
            triggerDateTime = triggerDateTime,
            leadTime = leadTime,
            alarmHour = triggerDateTime.hour,
            alarmMinute = triggerDateTime.minute,
            crossedMidnight = crossedMidnight,
            dayShift = dayShift,
            alarmLabel = alarmLabel,
            userHint = userHint
        )
    }

    /**
     * 为指定待办条目计算下一次强提醒的闹钟时间；若条目无时间或无后续日期返回 null。
     */
    fun computeScheduleForItem(
        item: TodoMemoItem,
        isWorkday: (LocalDate) -> Boolean,
        referenceDate: LocalDate = LocalDate.now()
    ): AlarmSchedule? {
        if (item.type != TodoItemType.TIMED_TODO) return null
        val dueHour = item.dueHour ?: return null
        val dueMinute = item.dueMinute ?: 0
        val nextDate = TodoRecurrenceEngine.resolveAlarmTargetDate(item, referenceDate, isWorkday)
            ?: return null
        return computeAlarmSchedule(
            dueDate = nextDate,
            dueHour = dueHour,
            dueMinute = dueMinute,
            leadTime = item.reminderLeadTime,
            title = item.title
        )
    }

    /**
     * 构造系统闹钟 Intent（始终 EXTRA_SKIP_UI = false，交由系统闹钟应用让用户确认保存）。
     */
    fun buildSetAlarmIntent(
        schedule: AlarmSchedule,
        repeatCalendarDays: ArrayList<Int>? = null
    ): Intent {
        return Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, schedule.alarmHour)
            putExtra(AlarmClock.EXTRA_MINUTES, schedule.alarmMinute)
            putExtra(AlarmClock.EXTRA_MESSAGE, schedule.alarmLabel)
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            if (!repeatCalendarDays.isNullOrEmpty()) {
                putIntegerArrayListExtra(AlarmClock.EXTRA_DAYS, repeatCalendarDays)
            }
        }
    }

    /**
     * 调起系统闹钟应用，内置 resolveActivity 检查与 ActivityNotFoundException / SecurityException 双重兜底。
     */
    fun launchSystemAlarm(
        context: Context,
        schedule: AlarmSchedule,
        repeatCalendarDays: ArrayList<Int>? = null
    ): AlarmLaunchResult {
        val intent = buildSetAlarmIntent(schedule, repeatCalendarDays).apply {
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        val resolved = try {
            intent.resolveActivity(context.packageManager) != null
        } catch (_: Exception) {
            false
        }

        return try {
            context.startActivity(intent)
            AlarmLaunchResult(
                launched = true,
                resolvedByPackageManager = resolved,
                schedule = schedule,
                message = schedule.userHint
            )
        } catch (_: ActivityNotFoundException) {
            AlarmLaunchResult(
                launched = false,
                resolvedByPackageManager = false,
                schedule = schedule,
                message = "未检测到系统闹钟应用，请手动设置 ${schedule.formatTriggerDateTime()} 闹钟"
            )
        } catch (_: SecurityException) {
            AlarmLaunchResult(
                launched = false,
                resolvedByPackageManager = resolved,
                schedule = schedule,
                message = "系统限制无法直接跳转闹钟，请手动设置 ${schedule.formatTriggerDateTime()} 闹钟"
            )
        }
    }

    /**
     * 一键为待办条目调起系统闹钟（自动判断纯每日/每周重复星期；涉及工作日规则或跨天偏移时不误设每周循环）。
     */
    fun launchForItem(
        context: Context,
        item: TodoMemoItem,
        isWorkday: (LocalDate) -> Boolean,
        referenceDate: LocalDate = LocalDate.now()
    ): AlarmLaunchResult {
        val schedule = computeScheduleForItem(item, isWorkday, referenceDate)
            ?: return AlarmLaunchResult(
                launched = false,
                resolvedByPackageManager = false,
                schedule = null,
                message = "请先为该待办设置具体日期与提醒时间"
            )

        val repeatDays = resolveSystemRepeatDays(item, schedule)
        return launchSystemAlarm(context, schedule, repeatDays)
    }

    private fun resolveSystemRepeatDays(
        item: TodoMemoItem,
        schedule: AlarmSchedule
    ): ArrayList<Int>? {
        if (item.nonWorkdayPolicy != NonWorkdayPolicy.AS_USUAL) return null
        return when (item.recurrenceRule) {
            RecurrenceRule.DAILY -> arrayListOf(
                Calendar.SUNDAY,
                Calendar.MONDAY,
                Calendar.TUESDAY,
                Calendar.WEDNESDAY,
                Calendar.THURSDAY,
                Calendar.FRIDAY,
                Calendar.SATURDAY
            )
            RecurrenceRule.WEEKLY -> {
                val baseIsoDays = if (item.weeklyDays.isNotEmpty()) {
                    item.weeklyDays
                } else {
                    val sd = item.startDateOrNull() ?: return null
                    setOf(sd.dayOfWeek.value)
                }
                val shifted = ArrayList<Int>(baseIsoDays.size)
                baseIsoDays.sorted().forEach { isoDay ->
                    val dow = DayOfWeek.of(isoDay).plus(schedule.dayShift.toLong())
                    shifted.add(toCalendarDayOfWeek(dow))
                }
                shifted
            }
            else -> null
        }
    }

    private fun toCalendarDayOfWeek(dayOfWeek: DayOfWeek): Int = when (dayOfWeek) {
        DayOfWeek.SUNDAY -> Calendar.SUNDAY
        DayOfWeek.MONDAY -> Calendar.MONDAY
        DayOfWeek.TUESDAY -> Calendar.TUESDAY
        DayOfWeek.WEDNESDAY -> Calendar.WEDNESDAY
        DayOfWeek.THURSDAY -> Calendar.THURSDAY
        DayOfWeek.FRIDAY -> Calendar.FRIDAY
        DayOfWeek.SATURDAY -> Calendar.SATURDAY
    }
}
