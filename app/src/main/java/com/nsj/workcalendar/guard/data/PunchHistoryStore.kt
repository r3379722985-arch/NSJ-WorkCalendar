package com.nsj.workcalendar.guard.data

import android.content.Context
import org.json.JSONObject
import java.time.LocalDate
import java.time.YearMonth

/**
 * 每日打卡历史持久化与月度考勤统计（纯本地离线）。
 */
object PunchHistoryStore {

    private const val PREF_NAME = "clock_guard_prefs"
    private const val KEY_PUNCH_HISTORY = "punch_history_json"

    @Volatile private var cachedRaw: String? = null
    @Volatile private var cachedMap: Map<String, DailyPunch>? = null

    data class DailyPunch(
        val morningTime: String = "",
        val eveningTime: String = ""
    ) {
        val hasMorning: Boolean get() = morningTime.isNotBlank()
        val hasEvening: Boolean get() = eveningTime.isNotBlank()
        val isComplete: Boolean get() = hasMorning && hasEvening
        val isPartial: Boolean get() = (hasMorning || hasEvening) && !isComplete

        fun workHoursOrNull(): Double? {
            val m = parseMinutes(morningTime) ?: return null
            val e = parseMinutes(eveningTime) ?: return null
            if (e <= m) return null
            return (e - m) / 60.0
        }
    }

    data class MonthAttendanceStats(
        val yearMonth: YearMonth,
        val scheduledWorkDays: Int,
        val fullPunchDays: Int,
        val partialPunchDays: Int,
        val missedPunchCount: Int,
        val totalWorkHours: Double,
        val totalOvertimeHours: Double,
        val leaveDays: Int,
        val maxWorkStreak: Int,
        val maxRestStreak: Int
    )

    fun invalidateCache() {
        cachedRaw = null
        cachedMap = null
    }

    fun getAll(context: Context): Map<String, DailyPunch> {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_PUNCH_HISTORY, null) ?: return emptyMap()
        if (raw == cachedRaw && cachedMap != null) return cachedMap!!

        val map = LinkedHashMap<String, DailyPunch>()
        try {
            val root = JSONObject(raw)
            val keys = root.keys()
            while (keys.hasNext()) {
                val dateKey = keys.next()
                try {
                    val obj = root.getJSONObject(dateKey)
                    val m = obj.optString("m", "")
                    val e = obj.optString("e", "")
                    if (m.isNotBlank() || e.isNotBlank()) {
                        map[dateKey] = DailyPunch(m, e)
                    }
                } catch (_: Exception) {
                }
            }
        } catch (_: Exception) {
        }
        cachedRaw = raw
        cachedMap = map
        return map
    }

    fun getForDate(context: Context, date: LocalDate): DailyPunch =
        getAll(context)[date.toString()] ?: DailyPunch()

    fun saveForDate(context: Context, date: LocalDate, morningTime: String, eveningTime: String) {
        val all = getAll(context).toMutableMap()
        val m = morningTime.trim()
        val e = eveningTime.trim()
        if (m.isEmpty() && e.isEmpty()) {
            all.remove(date.toString())
        } else {
            all[date.toString()] = DailyPunch(m, e)
        }
        replaceAll(context, all)
    }

    fun replaceAll(context: Context, records: Map<String, DailyPunch>) {
        val root = JSONObject()
        records.forEach { (dateKey, rec) ->
            if (rec.hasMorning || rec.hasEvening) {
                root.put(dateKey, JSONObject().apply {
                    put("m", rec.morningTime)
                    put("e", rec.eveningTime)
                })
            }
        }
        val raw = root.toString()
        context.applicationContext
            .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PUNCH_HISTORY, raw)
            .apply()
        cachedRaw = raw
        cachedMap = HashMap(records)
    }

    fun computeMonthStats(
        ym: YearMonth,
        yearCalendar: YearCalendar?,
        history: Map<String, DailyPunch>,
        today: LocalDate = LocalDate.now()
    ): MonthAttendanceStats {
        var scheduledWorkDays = 0
        var fullPunchDays = 0
        var partialPunchDays = 0
        var missedPunchCount = 0
        var totalWorkHours = 0.0
        var totalOvertimeHours = 0.0
        var leaveDays = 0
        var curWorkStreak = 0
        var maxWorkStreak = 0
        var curRestStreak = 0
        var maxRestStreak = 0

        for (d in 1..ym.lengthOfMonth()) {
            val date = ym.atDay(d)
            val info = CalendarRepository.resolveDayInfo(date, yearCalendar)
            val punch = history[date.toString()] ?: DailyPunch()

            if (info.leaveType != LeaveType.NONE) {
                leaveDays++
            }
            totalOvertimeHours += info.overtimeHours.toDouble()

            if (info.isEffectiveWorkingDay) {
                scheduledWorkDays++
                curWorkStreak++
                if (curWorkStreak > maxWorkStreak) maxWorkStreak = curWorkStreak
                curRestStreak = 0
            } else {
                curRestStreak++
                if (curRestStreak > maxRestStreak) maxRestStreak = curRestStreak
                curWorkStreak = 0
            }

            if (punch.isComplete) {
                fullPunchDays++
                punch.workHoursOrNull()?.let { totalWorkHours += it }
            } else if (punch.isPartial) {
                partialPunchDays++
                if (info.isEffectiveWorkingDay && date.isBefore(today)) {
                    missedPunchCount += 1
                }
            } else if (info.isEffectiveWorkingDay && date.isBefore(today)) {
                missedPunchCount += 2
            }
        }

        return MonthAttendanceStats(
            yearMonth = ym,
            scheduledWorkDays = scheduledWorkDays,
            fullPunchDays = fullPunchDays,
            partialPunchDays = partialPunchDays,
            missedPunchCount = missedPunchCount,
            totalWorkHours = totalWorkHours,
            totalOvertimeHours = totalOvertimeHours,
            leaveDays = leaveDays,
            maxWorkStreak = maxWorkStreak,
            maxRestStreak = maxRestStreak
        )
    }

    fun parseMinutes(timeStr: String): Int? {
        val m = Regex("(\\d{1,2}):(\\d{2})").find(timeStr) ?: return null
        val h = m.groupValues[1].toIntOrNull() ?: return null
        val min = m.groupValues[2].toIntOrNull() ?: return null
        if (h !in 0..23 || min !in 0..59) return null
        return h * 60 + min
    }
}
