package com.nsj.workcalendar.guard.data

import java.time.LocalDate

enum class DayType(
    val code: String,
    val label: String,
    val shortBadge: String,
    val isWorkingDay: Boolean
) {
    WORKDAY("WORK", "工作日", "", true),
    COMPENSATORY_WORK("COMP_WORK", "调休补班", "补", true),
    REST_DAY("REST", "休日休假", "休", false),
    STATUTORY_HOLIDAY("STATUTORY", "法定休假", "法", false);

    companion object {
        fun fromCode(code: String): DayType =
            entries.firstOrNull { it.code == code } ?: WORKDAY
    }
}

enum class LeaveType(val code: String, val label: String, val shortBadge: String) {
    NONE("NONE", "无请假", ""),
    ANNUAL("ANNUAL", "年假", "年"),
    PERSONAL("PERSONAL", "事假", "事"),
    SICK("SICK", "病假", "病"),
    COMP_OFF("COMP_OFF", "调休假", "调");

    companion object {
        fun fromCode(code: String): LeaveType =
            entries.firstOrNull { it.code == code } ?: NONE
    }
}

data class DayOverride(
    val type: DayType,
    val note: String = "",
    val leaveType: LeaveType = LeaveType.NONE,
    val overtimeHours: Float = 0f
)

data class DayInfo(
    val date: LocalDate,
    val type: DayType,
    val note: String = "",
    val leaveType: LeaveType = LeaveType.NONE,
    val overtimeHours: Float = 0f
) {
    /**
     * 实际是否需要出勤：当日为工作日/补班 且 未设为全天请假时为 true。
     * 智能工作闹钟与打卡守护均以此为依据（请假当天自动跳过闹钟）。
     */
    val isEffectiveWorkingDay: Boolean
        get() = type.isWorkingDay && leaveType == LeaveType.NONE

    val displayBadge: String
        get() = when {
            leaveType != LeaveType.NONE -> leaveType.shortBadge
            else -> type.shortBadge
        }

    val displayLabel: String
        get() = when {
            leaveType != LeaveType.NONE -> leaveType.label
            else -> type.label
        }
}

data class YearCalendar(
    val year: Int,
    val title: String,
    val overrides: Map<String, DayOverride>
)

enum class AlarmRepeatMode(val code: String, val label: String) {
    WORKDAYS_ONLY("WORKDAYS", "仅工作日(含补班，跳过请假)"),
    REST_DAYS_ONLY("REST_DAYS", "仅休息日/法定假"),
    EVERY_DAY("EVERY_DAY", "每天");

    companion object {
        fun fromCode(code: String): AlarmRepeatMode =
            entries.firstOrNull { it.code == code } ?: WORKDAYS_ONLY
    }
}

data class WorkAlarm(
    val id: Int,
    val hour: Int,
    val minute: Int,
    val label: String,
    val enabled: Boolean = true,
    val repeatMode: AlarmRepeatMode = AlarmRepeatMode.WORKDAYS_ONLY,
    val vibrate: Boolean = true,
    val fadeIn: Boolean = true,
    val ringtoneUri: String = "",
    val ringtoneTitle: String = ""
) {
    fun formatTime(): String = String.format("%02d:%02d", hour, minute)
}
