package com.nsj.workcalendar.guard.guard

import android.content.Context
import com.nsj.workcalendar.guard.data.CalendarRepository
import com.nsj.workcalendar.guard.data.DayInfo
import com.nsj.workcalendar.guard.data.YearCalendar
import java.time.LocalDate

object WorkdayResolver {

    data class WorkdayStatus(
        val isWorkday: Boolean,
        val label: String,
        val note: String,
        val source: String
    )

    fun resolve(context: Context, date: LocalDate = LocalDate.now()): WorkdayStatus {
        val repo = CalendarRepository(context)
        val cal = repo.getYearCalendar(date.year)
        val info = CalendarRepository.resolveDayInfo(date, cal)
        return fromDayInfo(info, cal)
    }

    fun fromDayInfo(info: DayInfo, yearCalendar: YearCalendar?): WorkdayStatus {
        val source = if (yearCalendar != null) {
            "应用内工作历 (${yearCalendar.title})"
        } else {
            "默认周一至周五规则"
        }
        return WorkdayStatus(
            isWorkday = info.isEffectiveWorkingDay,
            label = info.displayLabel,
            note = info.note,
            source = source
        )
    }
}
