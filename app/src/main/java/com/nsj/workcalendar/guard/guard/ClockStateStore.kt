package com.nsj.workcalendar.guard.guard

import android.content.Context
import android.content.SharedPreferences
import com.nsj.workcalendar.guard.data.PunchHistoryStore
import com.nsj.workcalendar.guard.widget.WidgetUpdater
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

object ClockStateStore {

    private const val PREF_NAME = "clock_guard_prefs"
    private const val KEY_MORNING_DONE_DATE = "morning_done_date"
    private const val KEY_MORNING_TIME_TEXT = "morning_time_text"
    private const val KEY_EVENING_DONE_DATE = "evening_done_date"
    private const val KEY_EVENING_TIME_TEXT = "evening_time_text"
    private const val KEY_SHIFT_START_HOUR = "shift_start_hour"
    private const val KEY_SHIFT_START_MINUTE = "shift_start_minute"
    private const val KEY_SHIFT_END_HOUR = "shift_end_hour"
    private const val KEY_SHIFT_END_MINUTE = "shift_end_minute"
    private const val KEY_MORNING_ALARM_HOUR = "morning_alarm_hour"
    private const val KEY_MORNING_ALARM_MINUTE = "morning_alarm_minute"
    private const val KEY_EVENING_ALARM_HOUR = "evening_alarm_hour"
    private const val KEY_EVENING_ALARM_MINUTE = "evening_alarm_minute"
    private const val KEY_EVENING_ENABLED = "evening_enabled"
    private const val KEY_UNLOCK_AUTO_CHECK = "unlock_auto_check"
    private const val KEY_WORKDAYS_ONLY = "workdays_only"
    private const val KEY_TARGET_PACKAGE = "target_package"
    private const val KEY_TARGET_LABEL = "target_label"
    private const val KEY_LAST_UNLOCK_CHECK_MS = "last_unlock_check_ms"
    private const val KEY_PENDING_CHECK_PERIOD = "pending_check_period"
    private const val KEY_PENDING_CHECK_START_MS = "pending_check_start_ms"
    private const val KEY_LAST_DEBUG_LOG = "last_debug_log"
    private const val KEY_GUARD_FADE_IN = "guard_fade_in"
    private const val KEY_GUARD_RINGTONE_URI = "guard_ringtone_uri"
    private const val KEY_GUARD_RINGTONE_TITLE = "guard_ringtone_title"
    private const val KEY_DETECTION_MODE = "detection_mode"
    private const val KEY_MIGRATED_USAGE_PRIMARY_V1 = "migrated_usage_primary_v1"
    private const val KEY_MORNING_DETECT_START_HOUR = "morning_detect_start_hour"
    private const val KEY_MORNING_DETECT_START_MINUTE = "morning_detect_start_minute"
    private const val KEY_MORNING_DETECT_END_HOUR = "morning_detect_end_hour"
    private const val KEY_MORNING_DETECT_END_MINUTE = "morning_detect_end_minute"
    private const val KEY_EVENING_DETECT_START_HOUR = "evening_detect_start_hour"
    private const val KEY_EVENING_DETECT_START_MINUTE = "evening_detect_start_minute"
    private const val KEY_EVENING_DETECT_END_HOUR = "evening_detect_end_hour"
    private const val KEY_EVENING_DETECT_END_MINUTE = "evening_detect_end_minute"
    private const val KEY_TODAY_RESET_DATE = "today_reset_date"
    private const val KEY_TODAY_RESET_MS = "today_reset_ms"
    private const val KEY_OVERTIME_DEFER_UNTIL = "overtime_defer_until_ms"

    const val MODE_ACCESSIBILITY = "accessibility"
    const val MODE_USAGE_STATS = "usage_stats"

    const val DEFAULT_MORNING_DETECT_START_HOUR = 7
    const val DEFAULT_MORNING_DETECT_START_MINUTE = 29
    const val DEFAULT_MORNING_DETECT_END_HOUR = 7
    const val DEFAULT_MORNING_DETECT_END_MINUTE = 58
    const val DEFAULT_EVENING_DETECT_START_HOUR = 16
    const val DEFAULT_EVENING_DETECT_START_MINUTE = 29
    const val DEFAULT_EVENING_DETECT_END_HOUR = 16
    const val DEFAULT_EVENING_DETECT_END_MINUTE = 40

    // 15秒超时自动复位，防止用户切走后误触发
    private const val PENDING_TIMEOUT_MS = 15_000L

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun todayStr(): String = LocalDate.now().toString()

    fun isWorkdayToday(context: Context): Boolean =
        WorkdayResolver.resolve(context, LocalDate.now()).isWorkday

    fun getTodayWorkdayStatus(context: Context): WorkdayResolver.WorkdayStatus =
        WorkdayResolver.resolve(context, LocalDate.now())

    fun isMorningDoneToday(context: Context): Boolean =
        prefs(context).getString(KEY_MORNING_DONE_DATE, "") == todayStr()

    fun getMorningTimeText(context: Context): String =
        if (isMorningDoneToday(context)) prefs(context).getString(KEY_MORNING_TIME_TEXT, "") ?: "" else ""

    fun markMorningDoneToday(context: Context, timeText: String) {
        val clean = timeText.ifBlank { LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")) }
        val today = LocalDate.now()
        prefs(context).edit()
            .putString(KEY_MORNING_DONE_DATE, today.toString())
            .putString(KEY_MORNING_TIME_TEXT, clean)
            .apply()
        val existing = PunchHistoryStore.getForDate(context, today)
        PunchHistoryStore.saveForDate(context, today, clean, existing.eveningTime)
        WidgetUpdater.updateAll(context)
    }

    fun isEveningDoneToday(context: Context): Boolean =
        prefs(context).getString(KEY_EVENING_DONE_DATE, "") == todayStr()

    fun getEveningTimeText(context: Context): String =
        if (isEveningDoneToday(context)) prefs(context).getString(KEY_EVENING_TIME_TEXT, "") ?: "" else ""

    fun markEveningDoneToday(context: Context, timeText: String) {
        val clean = timeText.ifBlank { LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")) }
        val today = LocalDate.now()
        prefs(context).edit()
            .putString(KEY_EVENING_DONE_DATE, today.toString())
            .putString(KEY_EVENING_TIME_TEXT, clean)
            .apply()
        val existing = PunchHistoryStore.getForDate(context, today)
        PunchHistoryStore.saveForDate(context, today, existing.morningTime, clean)
        WidgetUpdater.updateAll(context)
    }

    fun resetTodayStatus(context: Context) {
        val today = LocalDate.now()
        prefs(context).edit()
            .remove(KEY_MORNING_DONE_DATE)
            .remove(KEY_MORNING_TIME_TEXT)
            .remove(KEY_EVENING_DONE_DATE)
            .remove(KEY_EVENING_TIME_TEXT)
            .apply()
        prefs(context).edit()
            .putString(KEY_TODAY_RESET_DATE, today.toString())
            .putLong(KEY_TODAY_RESET_MS, System.currentTimeMillis())
            .remove(KEY_OVERTIME_DEFER_UNTIL)
            .apply()
        GuardAlarmReceiver.cancelOvertimeDefer(context)
        PunchHistoryStore.saveForDate(context, today, "", "")
        WidgetUpdater.updateAll(context)
    }

    fun syncTodayFromHistory(context: Context) {
        val today = LocalDate.now()
        val rec = PunchHistoryStore.getForDate(context, today)
        val edit = prefs(context).edit()
        if (rec.hasMorning) {
            edit.putString(KEY_MORNING_DONE_DATE, today.toString())
            edit.putString(KEY_MORNING_TIME_TEXT, rec.morningTime)
        } else {
            edit.remove(KEY_MORNING_DONE_DATE).remove(KEY_MORNING_TIME_TEXT)
        }
        if (rec.hasEvening) {
            edit.putString(KEY_EVENING_DONE_DATE, today.toString())
            edit.putString(KEY_EVENING_TIME_TEXT, rec.eveningTime)
        } else {
            edit.remove(KEY_EVENING_DONE_DATE).remove(KEY_EVENING_TIME_TEXT)
        }
        edit.apply()
    }

    fun getShiftStart(context: Context): Pair<Int, Int> {
        val p = prefs(context)
        return p.getInt(KEY_SHIFT_START_HOUR, 8) to p.getInt(KEY_SHIFT_START_MINUTE, 0)
    }

    fun setShiftStart(context: Context, hour: Int, minute: Int) {
        prefs(context).edit()
            .putInt(KEY_SHIFT_START_HOUR, hour)
            .putInt(KEY_SHIFT_START_MINUTE, minute)
            .apply()
    }

    fun getShiftEnd(context: Context): Pair<Int, Int> {
        val p = prefs(context)
        return p.getInt(KEY_SHIFT_END_HOUR, 16) to p.getInt(KEY_SHIFT_END_MINUTE, 30)
    }

    fun setShiftEnd(context: Context, hour: Int, minute: Int) {
        prefs(context).edit()
            .putInt(KEY_SHIFT_END_HOUR, hour)
            .putInt(KEY_SHIFT_END_MINUTE, minute)
            .apply()
    }

    fun getMorningAlarm(context: Context): Pair<Int, Int> {
        val p = prefs(context)
        return p.getInt(KEY_MORNING_ALARM_HOUR, 7) to p.getInt(KEY_MORNING_ALARM_MINUTE, 50)
    }

    fun setMorningAlarm(context: Context, hour: Int, minute: Int) {
        prefs(context).edit()
            .putInt(KEY_MORNING_ALARM_HOUR, hour)
            .putInt(KEY_MORNING_ALARM_MINUTE, minute)
            .apply()
    }

    fun getEveningAlarm(context: Context): Pair<Int, Int> {
        val p = prefs(context)
        return p.getInt(KEY_EVENING_ALARM_HOUR, 16) to p.getInt(KEY_EVENING_ALARM_MINUTE, 40)
    }

    fun setEveningAlarm(context: Context, hour: Int, minute: Int) {
        prefs(context).edit()
            .putInt(KEY_EVENING_ALARM_HOUR, hour)
            .putInt(KEY_EVENING_ALARM_MINUTE, minute)
            .apply()
    }

    fun isEveningEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_EVENING_ENABLED, true)

    fun setEveningEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_EVENING_ENABLED, enabled).apply()
    }

    fun isUnlockAutoCheckEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_UNLOCK_AUTO_CHECK, true)

    fun setUnlockAutoCheckEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_UNLOCK_AUTO_CHECK, enabled).apply()
    }

    fun isWorkdaysOnly(context: Context): Boolean =
        prefs(context).getBoolean(KEY_WORKDAYS_ONLY, true)

    fun setWorkdaysOnly(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_WORKDAYS_ONLY, enabled).apply()
    }

    fun getTargetPackage(context: Context): String =
        prefs(context).getString(KEY_TARGET_PACKAGE, "") ?: ""

    fun getTargetLabel(context: Context): String =
        prefs(context).getString(KEY_TARGET_LABEL, "") ?: ""

    fun setTargetApp(context: Context, packageName: String, label: String) {
        prefs(context).edit()
            .putString(KEY_TARGET_PACKAGE, packageName)
            .putString(KEY_TARGET_LABEL, label)
            .apply()
    }

    fun canRunUnlockCheck(context: Context, cooldownMs: Long = 120_000L): Boolean {
        val last = prefs(context).getLong(KEY_LAST_UNLOCK_CHECK_MS, 0L)
        return System.currentTimeMillis() - last >= cooldownMs
    }

    fun recordUnlockCheckTime(context: Context) {
        prefs(context).edit().putLong(KEY_LAST_UNLOCK_CHECK_MS, System.currentTimeMillis()).apply()
    }

    fun startPendingAutoCheck(context: Context, period: String) {
        prefs(context).edit()
            .putString(KEY_PENDING_CHECK_PERIOD, period)
            .putLong(KEY_PENDING_CHECK_START_MS, System.currentTimeMillis())
            .apply()
    }

    fun clearPendingAutoCheck(context: Context) {
        prefs(context).edit()
            .remove(KEY_PENDING_CHECK_PERIOD)
            .remove(KEY_PENDING_CHECK_START_MS)
            .apply()
    }

    fun getActivePendingPeriod(context: Context): String {
        val p = prefs(context)
        val period = p.getString(KEY_PENDING_CHECK_PERIOD, "") ?: ""
        val startMs = p.getLong(KEY_PENDING_CHECK_START_MS, 0L)
        if (period.isEmpty() || System.currentTimeMillis() - startMs > PENDING_TIMEOUT_MS) {
            if (period.isNotEmpty()) clearPendingAutoCheck(context)
            return ""
        }
        return period
    }

    fun getPendingCheckStartMs(context: Context): Long =
        prefs(context).getLong(KEY_PENDING_CHECK_START_MS, 0L)

    fun saveDebugLog(context: Context, msg: String) {
        val clean = msg.trim()
        if (clean.isEmpty()) return
        val ts = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"))
        val newLine = "[$ts] $clean"
        val lines = getLastDebugLog(context)
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toMutableList()
        val firstBody = lines.firstOrNull()?.substringAfter("] ", "") ?: ""
        if (lines.isNotEmpty() && firstBody == clean) {
            lines[0] = newLine
        } else {
            lines.add(0, newLine)
        }
        val merged = lines.take(6).joinToString("\n")
        prefs(context).edit().putString(KEY_LAST_DEBUG_LOG, merged).apply()
    }

    fun getLastDebugLog(context: Context): String =
        prefs(context).getString(KEY_LAST_DEBUG_LOG, "") ?: ""

    fun isGuardFadeInEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_GUARD_FADE_IN, true)

    fun setGuardFadeInEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_GUARD_FADE_IN, enabled).apply()
    }

    fun getGuardRingtoneUri(context: Context): String =
        prefs(context).getString(KEY_GUARD_RINGTONE_URI, "") ?: ""

    fun getGuardRingtoneTitle(context: Context): String =
        prefs(context).getString(KEY_GUARD_RINGTONE_TITLE, "") ?: ""

    fun setGuardRingtone(context: Context, uri: String, title: String) {
        prefs(context).edit()
            .putString(KEY_GUARD_RINGTONE_URI, uri)
            .putString(KEY_GUARD_RINGTONE_TITLE, title)
            .apply()
    }

    fun getMorningDetectStart(context: Context): Pair<Int, Int> {
        val p = prefs(context)
        return p.getInt(KEY_MORNING_DETECT_START_HOUR, DEFAULT_MORNING_DETECT_START_HOUR).coerceIn(0, 23) to
            p.getInt(KEY_MORNING_DETECT_START_MINUTE, DEFAULT_MORNING_DETECT_START_MINUTE).coerceIn(0, 59)
    }

    fun setMorningDetectStart(context: Context, hour: Int, minute: Int) {
        prefs(context).edit()
            .putInt(KEY_MORNING_DETECT_START_HOUR, hour.coerceIn(0, 23))
            .putInt(KEY_MORNING_DETECT_START_MINUTE, minute.coerceIn(0, 59))
            .apply()
    }

    fun getMorningDetectEnd(context: Context): Pair<Int, Int> {
        val p = prefs(context)
        return p.getInt(KEY_MORNING_DETECT_END_HOUR, DEFAULT_MORNING_DETECT_END_HOUR).coerceIn(0, 23) to
            p.getInt(KEY_MORNING_DETECT_END_MINUTE, DEFAULT_MORNING_DETECT_END_MINUTE).coerceIn(0, 59)
    }

    fun setMorningDetectEnd(context: Context, hour: Int, minute: Int) {
        prefs(context).edit()
            .putInt(KEY_MORNING_DETECT_END_HOUR, hour.coerceIn(0, 23))
            .putInt(KEY_MORNING_DETECT_END_MINUTE, minute.coerceIn(0, 59))
            .apply()
    }

    fun getEveningDetectStart(context: Context): Pair<Int, Int> {
        val p = prefs(context)
        return p.getInt(KEY_EVENING_DETECT_START_HOUR, DEFAULT_EVENING_DETECT_START_HOUR).coerceIn(0, 23) to
            p.getInt(KEY_EVENING_DETECT_START_MINUTE, DEFAULT_EVENING_DETECT_START_MINUTE).coerceIn(0, 59)
    }

    fun setEveningDetectStart(context: Context, hour: Int, minute: Int) {
        prefs(context).edit()
            .putInt(KEY_EVENING_DETECT_START_HOUR, hour.coerceIn(0, 23))
            .putInt(KEY_EVENING_DETECT_START_MINUTE, minute.coerceIn(0, 59))
            .apply()
    }

    fun getEveningDetectEnd(context: Context): Pair<Int, Int> {
        val p = prefs(context)
        return p.getInt(KEY_EVENING_DETECT_END_HOUR, DEFAULT_EVENING_DETECT_END_HOUR).coerceIn(0, 23) to
            p.getInt(KEY_EVENING_DETECT_END_MINUTE, DEFAULT_EVENING_DETECT_END_MINUTE).coerceIn(0, 59)
    }

    fun setEveningDetectEnd(context: Context, hour: Int, minute: Int) {
        prefs(context).edit()
            .putInt(KEY_EVENING_DETECT_END_HOUR, hour.coerceIn(0, 23))
            .putInt(KEY_EVENING_DETECT_END_MINUTE, minute.coerceIn(0, 59))
            .apply()
    }

    fun ensurePrimaryUsageStatsMode(context: Context) {
        val p = prefs(context)
        if (!p.getBoolean(KEY_MIGRATED_USAGE_PRIMARY_V1, false)) {
            p.edit()
                .putString(KEY_DETECTION_MODE, MODE_USAGE_STATS)
                .putBoolean(KEY_MIGRATED_USAGE_PRIMARY_V1, true)
                .apply()
        }
    }

    fun getDetectionMode(context: Context): String {
        ensurePrimaryUsageStatsMode(context)
        return prefs(context).getString(KEY_DETECTION_MODE, MODE_USAGE_STATS) ?: MODE_USAGE_STATS
    }

    fun setDetectionMode(context: Context, mode: String) {
        val clean = if (mode == MODE_ACCESSIBILITY) MODE_ACCESSIBILITY else MODE_USAGE_STATS
        prefs(context).edit()
            .putString(KEY_DETECTION_MODE, clean)
            .putBoolean(KEY_MIGRATED_USAGE_PRIMARY_V1, true)
            .apply()
    }

    fun isUsageStatsMode(context: Context): Boolean = getDetectionMode(context) == MODE_USAGE_STATS

    fun getTodayResetTimestampMs(context: Context): Long {
        val p = prefs(context)
        return if (p.getString(KEY_TODAY_RESET_DATE, "") == todayStr()) {
            p.getLong(KEY_TODAY_RESET_MS, 0L)
        } else {
            0L
        }
    }

    fun getShiftMidpointMinutes(context: Context): Int {
        val (sH, sM) = getShiftStart(context)
        val (eH, eM) = getShiftEnd(context)
        val start = sH * 60 + sM
        val end = eH * 60 + eM
        return if (end > start) (start + end) / 2 else 12 * 60
    }

    fun setOvertimeDeferUntil(context: Context, untilMs: Long) {
        prefs(context).edit().putLong(KEY_OVERTIME_DEFER_UNTIL, untilMs).apply()
    }

    fun getOvertimeDeferUntil(context: Context): Long =
        prefs(context).getLong(KEY_OVERTIME_DEFER_UNTIL, 0L)

    fun clearOvertimeDefer(context: Context) {
        prefs(context).edit().remove(KEY_OVERTIME_DEFER_UNTIL).apply()
    }

    fun formatHHmm(hour: Int, minute: Int): String = String.format("%02d:%02d", hour, minute)
}
