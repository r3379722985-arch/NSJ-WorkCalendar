package com.nsj.workcalendar.guard.data

object Default2027Calendar {

    fun create(): YearCalendar {
        val map = LinkedHashMap<String, DayOverride>()

        // 13天国家法定节假日
        val statutory = mapOf(
            "2027-01-01" to "元旦",
            "2027-02-05" to "春节(除夕)",
            "2027-02-06" to "春节(初一)",
            "2027-02-07" to "春节(初二)",
            "2027-02-08" to "春节(初三)",
            "2027-04-05" to "清明节",
            "2027-05-01" to "劳动节",
            "2027-05-02" to "劳动节",
            "2027-06-09" to "端午节",
            "2027-09-15" to "中秋节",
            "2027-10-01" to "国庆节",
            "2027-10-02" to "国庆节",
            "2027-10-03" to "国庆节"
        )
        statutory.forEach { (date, name) ->
            map[date] = DayOverride(DayType.STATUTORY_HOLIDAY, name)
        }


        // 节假日顺延休日
        val extraRest = mapOf(
            "2027-02-09" to "春节休日顺延",
            "2027-02-10" to "春节休日顺延",
            "2027-05-03" to "劳动节休日顺延",
            "2027-05-04" to "劳动节休日顺延",
            "2027-10-04" to "国庆节休日顺延",
            "2027-10-05" to "国庆节休日顺延"
        )
        extraRest.forEach { (date, note) ->
            map[date] = DayOverride(DayType.REST_DAY, note)
        }

        for (d in listOf("2027-01-31", "2027-02-14", "2027-09-26")) {
            map[d] = DayOverride(DayType.COMPENSATORY_WORK, "全国安排补班")
        }

        // 调休补班 <-> 调休放假
        val swaps = listOf(
            "2027-01-09" to "2027-01-04",
            "2027-01-16" to "2027-02-11",
            "2027-01-30" to "2027-02-12",
            "2027-02-20" to "2027-02-15",
            "2027-02-27" to "2027-02-16",
            "2027-04-10" to "2027-04-06",
            "2027-05-08" to "2027-05-05",
            "2027-05-22" to "2027-09-17",
            "2027-06-05" to "2027-06-10",
            "2027-06-19" to "2027-06-11",
            "2027-07-31" to "2027-08-09",
            "2027-08-21" to "2027-08-10",
            "2027-08-28" to "2027-08-11",
            "2027-09-04" to "2027-09-16",
            "2027-09-25" to "2027-10-06",
            "2027-10-09" to "2027-10-07",
            "2027-10-23" to "2027-10-08",
            "2027-11-20" to "2027-12-28",
            "2027-12-04" to "2027-12-29",
            "2027-12-18" to "2027-12-30",
            "2027-12-25" to "2027-12-31"
        )
        swaps.forEach { (workSat, restDay) ->
            val restShort = restDay.substring(5).replace('-', '/')
            val workShort = workSat.substring(5).replace('-', '/')
            map[workSat] = DayOverride(DayType.COMPENSATORY_WORK, "调休补班(调至$restShort)")
            map[restDay] = DayOverride(DayType.REST_DAY, "调休放假(${workShort}补班)")
        }

        return YearCalendar(
            year = 2027,
            title = "NSJ 2027年工作日历（暂定版）",
            overrides = map
        )
    }
}
