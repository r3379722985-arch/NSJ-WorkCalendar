package com.nsj.workcalendar.guard.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.temporal.ChronoUnit

class CalendarRepository(context: Context) {

    companion object {
        private const val PREFS_NAME = "nsj_work_calendar_prefs"
        private const val KEY_CALENDARS = "calendars_json"
        private const val KEY_ALARMS = "alarms_json"

        // 轻量内存缓存：避免月历渲染与6种小组件刷新在主线程重复反序列化大JSON
        @Volatile private var defaultsEnsured = false
        @Volatile private var cachedCalRaw: String? = null
        @Volatile private var cachedCalendars: Map<Int, YearCalendar>? = null
        @Volatile private var cachedAlarmsRaw: String? = null
        @Volatile private var cachedAlarms: List<WorkAlarm>? = null
        private val yearStatsCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Int, Int>>()

        fun invalidateCache() {
            cachedCalRaw = null
            cachedCalendars = null
            cachedAlarmsRaw = null
            cachedAlarms = null
            yearStatsCache.clear()
        }

        fun resolveDayInfo(date: LocalDate, yearCalendar: YearCalendar?): DayInfo {
            val ov = yearCalendar?.overrides?.get(date.toString())
            if (ov != null) {
                return DayInfo(
                    date = date,
                    type = ov.type,
                    note = ov.note,
                    leaveType = ov.leaveType,
                    overtimeHours = ov.overtimeHours
                )
            }
            val isWeekend = date.dayOfWeek == DayOfWeek.SATURDAY || date.dayOfWeek == DayOfWeek.SUNDAY
            return if (isWeekend) {
                DayInfo(date, DayType.REST_DAY, "周末双休")
            } else {
                DayInfo(date, DayType.WORKDAY, "")
            }
        }

        fun matchesAlarmDay(alarm: WorkAlarm, info: DayInfo): Boolean = when (alarm.repeatMode) {
            AlarmRepeatMode.WORKDAYS_ONLY -> info.isEffectiveWorkingDay
            AlarmRepeatMode.REST_DAYS_ONLY -> !info.isEffectiveWorkingDay
            AlarmRepeatMode.EVERY_DAY -> true
        }

        fun computeYearStats(year: Int, yearCalendar: YearCalendar?): Pair<Int, Int> {
            var work = 0
            var rest = 0
            var cur = LocalDate.of(year, 1, 1)
            val end = LocalDate.of(year, 12, 31)
            while (!cur.isAfter(end)) {
                if (resolveDayInfo(cur, yearCalendar).isEffectiveWorkingDay) work++ else rest++
                cur = cur.plusDays(1)
            }
            return work to rest
        }
    }

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    init {
        if (!defaultsEnsured) {
            ensureDefaults()
            defaultsEnsured = true
        }
    }

    private fun ensureDefaults() {
        val calendars = loadAllCalendarsInternal().toMutableMap()
        var changed = false
        if (!calendars.containsKey(2026)) {
            calendars[2026] = Default2026Calendar.create()
            changed = true
        }
        if (!calendars.containsKey(2027)) {
            calendars[2027] = Default2027Calendar.create()
            changed = true
        }
        if (changed) {
            saveAllCalendarsInternal(calendars)
        }
        if (!prefs.contains(KEY_ALARMS)) {
            val defaults = listOf(
                WorkAlarm(1, 7, 0, "工作日起床", true, AlarmRepeatMode.WORKDAYS_ONLY, true),
                WorkAlarm(2, 7, 30, "准备出门 / 考勤提醒", false, AlarmRepeatMode.WORKDAYS_ONLY, true)
            )
            saveAlarms(defaults)
        }
    }

    fun getAllCalendars(): Map<Int, YearCalendar> = loadAllCalendarsInternal()

    fun getYearCalendar(year: Int): YearCalendar? = loadAllCalendarsInternal()[year]

    fun saveYearCalendar(calendar: YearCalendar) {
        val all = loadAllCalendarsInternal().toMutableMap()
        all[calendar.year] = calendar
        saveAllCalendarsInternal(all)
    }

    fun replaceAllCalendars(calendars: Map<Int, YearCalendar>) {
        saveAllCalendarsInternal(calendars)
    }

    fun batchUpdateRange(
        startDate: LocalDate,
        endDate: LocalDate,
        type: DayType,
        leaveType: LeaveType,
        note: String
    ): Int {
        val from = if (startDate.isAfter(endDate)) endDate else startDate
        val to = if (startDate.isAfter(endDate)) startDate else endDate
        val all = loadAllCalendarsInternal().toMutableMap()
        var count = 0
        var cur = from
        while (!cur.isAfter(to) && count < 400) {
            val year = cur.year
            val existing = all[year] ?: YearCalendar(year, "${year}年工作日历", emptyMap())
            val overrides = existing.overrides.toMutableMap()
            val prevOt = overrides[cur.toString()]?.overtimeHours ?: 0f
            overrides[cur.toString()] = DayOverride(
                type = type,
                note = note.trim(),
                leaveType = leaveType,
                overtimeHours = prevOt
            )
            all[year] = existing.copy(overrides = overrides)
            count++
            cur = cur.plusDays(1)
        }
        saveAllCalendarsInternal(all)
        return count
    }

    fun updateSingleDay(
        date: LocalDate,
        type: DayType,
        note: String,
        leaveType: LeaveType = LeaveType.NONE,
        overtimeHours: Float = 0f
    ) {
        val all = loadAllCalendarsInternal().toMutableMap()
        val existing = all[date.year] ?: YearCalendar(
            year = date.year,
            title = "${date.year}年工作日历",
            overrides = emptyMap()
        )
        val mutable = LinkedHashMap(existing.overrides)
        val isWeekend = date.dayOfWeek == DayOfWeek.SATURDAY || date.dayOfWeek == DayOfWeek.SUNDAY
        val cleanOt = overtimeHours.coerceIn(0f, 24f)
        val isDefault = leaveType == LeaveType.NONE &&
            cleanOt == 0f &&
            ((!isWeekend && type == DayType.WORKDAY && note.isBlank()) ||
                (isWeekend && type == DayType.REST_DAY && (note.isBlank() || note == "周末双休")))
        if (isDefault) {
            mutable.remove(date.toString())
        } else {
            mutable[date.toString()] = DayOverride(type, note, leaveType, cleanOt)
        }
        all[date.year] = existing.copy(overrides = mutable)
        saveAllCalendarsInternal(all)
    }

    fun clearSingleDayOverride(date: LocalDate) {
        val all = loadAllCalendarsInternal().toMutableMap()
        val year = date.year
        val base = all[year] ?: return
        val newOverrides = base.overrides.toMutableMap()
        if (newOverrides.remove(date.toString()) != null) {
            all[year] = base.copy(overrides = newOverrides)
            saveAllCalendarsInternal(all)
        }
    }

    fun getDayInfo(date: LocalDate): DayInfo =
        resolveDayInfo(date, getYearCalendar(date.year))

    fun getMonthStats(ym: YearMonth): Pair<Int, Int> {
        val cal = getYearCalendar(ym.year)
        var work = 0
        for (d in 1..ym.lengthOfMonth()) {
            if (resolveDayInfo(ym.atDay(d), cal).isEffectiveWorkingDay) work++
        }
        return work to ym.lengthOfMonth()
    }

    fun getYearStats(year: Int): Pair<Int, Int> {
        val cal = getYearCalendar(year)
        val rawKey = "$year:${cachedCalRaw?.hashCode() ?: 0}"
        return yearStatsCache.getOrPut(rawKey) {
            computeYearStats(year, cal)
        }
    }

    fun getCountdownText(today: LocalDate = LocalDate.now()): String {
        val todayInfo = getDayInfo(today)
        return if (todayInfo.isEffectiveWorkingDay) {
            var nextRest: LocalDate? = null
            for (i in 1..30) {
                val d = today.plusDays(i.toLong())
                if (!getDayInfo(d).isEffectiveWorkingDay) {
                    nextRest = d
                    break
                }
            }
            if (nextRest == null) {
                "连续工作中"
            } else {
                val diff = ChronoUnit.DAYS.between(today, nextRest)
                val label = when (diff) {
                    1L -> "明天休息"
                    2L -> "后天休息"
                    else -> "距休息还有 ${diff} 天"
                }
                val note = getDayInfo(nextRest).note
                if (note.isNotBlank() && note != "周末双休") "$label · $note" else label
            }
        } else {
            var nextWork: LocalDate? = null
            for (i in 1..30) {
                val d = today.plusDays(i.toLong())
                if (getDayInfo(d).isEffectiveWorkingDay) {
                    nextWork = d
                    break
                }
            }
            if (nextWork == null) {
                "休假中"
            } else {
                val diff = ChronoUnit.DAYS.between(today, nextWork)
                when (diff) {
                    1L -> "休假中 · 明天上班"
                    2L -> "休假中 · 后天上班"
                    else -> "休假中 · ${diff}天后上班"
                }
            }
        }
    }

    // ---- Work Alarms ----

    fun getAlarms(): List<WorkAlarm> {
        val raw = prefs.getString(KEY_ALARMS, null) ?: return emptyList()
        if (raw == cachedAlarmsRaw && cachedAlarms != null) {
            return cachedAlarms!!
        }
        val list = ArrayList<WorkAlarm>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                try {
                    val o = arr.getJSONObject(i)
                    list.add(
                        WorkAlarm(
                            id = o.getInt("id"),
                            hour = o.getInt("hour").coerceIn(0, 23),
                            minute = o.getInt("minute").coerceIn(0, 59),
                            label = o.optString("label", "工作日闹钟"),
                            enabled = o.optBoolean("enabled", true),
                            repeatMode = AlarmRepeatMode.fromCode(o.optString("repeatMode", "WORKDAYS")),
                            vibrate = o.optBoolean("vibrate", true),
                            fadeIn = o.optBoolean("fadeIn", true),
                            ringtoneUri = o.optString("ringtoneUri", ""),
                            ringtoneTitle = o.optString("ringtoneTitle", "")
                        )
                    )
                } catch (_: Exception) {
                    // 单条损坏跳过，不影响其余闹钟加载
                }
            }
        } catch (_: Exception) {
        }
        val sorted = list.sortedWith(compareBy<WorkAlarm> { it.hour }.thenBy { it.minute })
        cachedAlarmsRaw = raw
        cachedAlarms = sorted
        return sorted
    }

    fun saveAlarms(alarms: List<WorkAlarm>) {
        val arr = JSONArray()
        alarms.forEach { a ->
            arr.put(JSONObject().apply {
                put("id", a.id)
                put("hour", a.hour)
                put("minute", a.minute)
                put("label", a.label)
                put("enabled", a.enabled)
                put("repeatMode", a.repeatMode.code)
                put("vibrate", a.vibrate)
                put("fadeIn", a.fadeIn)
                put("ringtoneUri", a.ringtoneUri)
                put("ringtoneTitle", a.ringtoneTitle)
            })
        }
        val raw = arr.toString()
        prefs.edit().putString(KEY_ALARMS, raw).apply()
        cachedAlarmsRaw = raw
        cachedAlarms = alarms.sortedWith(compareBy<WorkAlarm> { it.hour }.thenBy { it.minute })
    }

    fun upsertAlarm(alarm: WorkAlarm): WorkAlarm {
        val list = getAlarms().toMutableList()
        val finalAlarm = if (alarm.id <= 0) {
            val nextId = (list.maxOfOrNull { it.id } ?: 0) + 1
            alarm.copy(id = nextId)
        } else {
            alarm
        }
        val idx = list.indexOfFirst { it.id == finalAlarm.id }
        if (idx >= 0) list[idx] = finalAlarm else list.add(finalAlarm)
        saveAlarms(list)
        return finalAlarm
    }

    fun deleteAlarm(alarmId: Int) {
        saveAlarms(getAlarms().filter { it.id != alarmId })
    }

    fun matchesAlarmDay(alarm: WorkAlarm, date: LocalDate): Boolean =
        matchesAlarmDay(alarm, getDayInfo(date))

    fun findNextTriggerDateTime(
        alarm: WorkAlarm,
        fromTime: LocalDateTime = LocalDateTime.now()
    ): LocalDateTime? {
        if (!alarm.enabled) return null
        var date = fromTime.toLocalDate()
        for (i in 0..366) {
            if (matchesAlarmDay(alarm, date)) {
                val candidate = date.atTime(alarm.hour, alarm.minute)
                if (candidate.isAfter(fromTime)) {
                    return candidate
                }
            }
            date = date.plusDays(1)
        }
        return null
    }

    fun getNextAlarmSummary(now: LocalDateTime = LocalDateTime.now()): String {
        val next = getAlarms()
            .filter { it.enabled }
            .mapNotNull { alarm -> findNextTriggerDateTime(alarm, now)?.let { it to alarm } }
            .minByOrNull { it.first }
            ?: return "暂无启用闹钟"

        val dt = next.first
        val today = now.toLocalDate()
        val dayStr = when (ChronoUnit.DAYS.between(today, dt.toLocalDate())) {
            0L -> "今天"
            1L -> "明天"
            2L -> "后天"
            else -> "${dt.monthValue}/${dt.dayOfMonth}"
        }
        return "下次闹钟 $dayStr ${String.format("%02d:%02d", dt.hour, dt.minute)}"
    }

    fun getRawCalendarsJson(): String = prefs.getString(KEY_CALENDARS, "{}") ?: "{}"

    fun getRawAlarmsJson(): String = prefs.getString(KEY_ALARMS, "[]") ?: "[]"

    private fun loadAllCalendarsInternal(): Map<Int, YearCalendar> {
        val raw = prefs.getString(KEY_CALENDARS, null) ?: return emptyMap()
        if (raw == cachedCalRaw && cachedCalendars != null) {
            return cachedCalendars!!
        }
        val result = LinkedHashMap<Int, YearCalendar>()
        try {
            val root = JSONObject(raw)
            val keys = root.keys()
            while (keys.hasNext()) {
                val yearKey = keys.next()
                val yearInt = yearKey.toIntOrNull() ?: continue
                try {
                    val obj = root.getJSONObject(yearKey)
                    val title = obj.optString("title", "${yearInt}年工作日历")
                    val ovObj = obj.optJSONObject("overrides")
                    val overrides = LinkedHashMap<String, DayOverride>()
                    if (ovObj != null) {
                        val dKeys = ovObj.keys()
                        while (dKeys.hasNext()) {
                            val dateStr = dKeys.next()
                            try {
                                val item = ovObj.getJSONObject(dateStr)
                                overrides[dateStr] = DayOverride(
                                    type = DayType.fromCode(item.optString("type", "WORK")),
                                    note = item.optString("note", ""),
                                    leaveType = LeaveType.fromCode(item.optString("leaveType", "NONE")),
                                    overtimeHours = item.optDouble("overtimeHours", 0.0).toFloat().coerceIn(0f, 24f)
                                )
                            } catch (_: Exception) {
                            }
                        }
                    }
                    result[yearInt] = YearCalendar(yearInt, title, overrides)
                } catch (_: Exception) {
                }
            }
        } catch (_: Exception) {
        }
        cachedCalRaw = raw
        cachedCalendars = result
        return result
    }

    private fun saveAllCalendarsInternal(calendars: Map<Int, YearCalendar>) {
        val root = JSONObject()
        calendars.forEach { (year, cal) ->
            val obj = JSONObject()
            obj.put("title", cal.title)
            val ovObj = JSONObject()
            cal.overrides.forEach { (dateStr, ov) ->
                ovObj.put(dateStr, JSONObject().apply {
                    put("type", ov.type.code)
                    put("note", ov.note)
                    if (ov.leaveType != LeaveType.NONE) put("leaveType", ov.leaveType.code)
                    if (ov.overtimeHours > 0f) put("overtimeHours", ov.overtimeHours.toDouble())
                })
            }
            obj.put("overrides", ovObj)
            root.put(year.toString(), obj)
        }
        val raw = root.toString()
        prefs.edit().putString(KEY_CALENDARS, raw).apply()
        cachedCalRaw = raw
        cachedCalendars = HashMap(calendars)
        yearStatsCache.clear()
    }
}
