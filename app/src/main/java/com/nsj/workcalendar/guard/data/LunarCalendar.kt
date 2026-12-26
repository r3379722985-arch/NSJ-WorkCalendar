package com.nsj.workcalendar.guard.data

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * 纯本地离线农历与传统节日算法（天文朔望月精算表，覆盖 2020–2035 年）。
 */
object LunarCalendar {

    data class LunarDate(
        val year: Int,
        val month: Int,
        val day: Int,
        val isLeap: Boolean,
        val festival: String? = null
    ) {
        fun shortLabel(): String {
            if (!festival.isNullOrEmpty()) return festival
            return if (day == 1) {
                (if (isLeap) "闰" else "") + MONTH_NAMES[month - 1]
            } else {
                DAY_NAMES[day - 1]
            }
        }

        fun fullLabel(): String {
            val mName = (if (isLeap) "闰" else "") + MONTH_NAMES[month - 1]
            val dName = DAY_NAMES[day - 1]
            return if (!festival.isNullOrEmpty()) "$mName$dName · $festival" else "$mName$dName"
        }
    }

    private val BASE_DATE = LocalDate.of(2020, 1, 25) // 2020年正月初一
    private const val MIN_YEAR = 2020
    private const val MAX_YEAR = 2035

    private val LUNAR_INFO = intArrayOf(
        0x07954, // 2020
        0x06aa0, // 2021
        0x0ad50, // 2022
        0x05b52, // 2023
        0x04b60, // 2024
        0x0a6e6, // 2025
        0x0a4e0, // 2026
        0x0d260, // 2027
        0x0ea65, // 2028
        0x0d530, // 2029
        0x05aa0, // 2030
        0x076a3, // 2031
        0x096d0, // 2032
        0x04afb, // 2033
        0x04ad0, // 2034
        0x0a4d0  // 2035
    )

    private val MONTH_NAMES = arrayOf(
        "正月", "二月", "三月", "四月", "五月", "六月",
        "七月", "八月", "九月", "十月", "冬月", "腊月"
    )

    private val DAY_NAMES = arrayOf(
        "初一", "初二", "初三", "初四", "初五", "初六", "初七", "初八", "初九", "初十",
        "十一", "十二", "十三", "十四", "十五", "十六", "十七", "十八", "十九", "二十",
        "廿一", "廿二", "廿三", "廿四", "廿五", "廿六", "廿七", "廿八", "廿九", "三十"
    )

    fun fromSolar(date: LocalDate): LunarDate? {
        if (date.isBefore(BASE_DATE) || date.year > MAX_YEAR + 1) return null
        var offset = ChronoUnit.DAYS.between(BASE_DATE, date).toInt()
        if (offset < 0) return null

        var yearIdx = 0
        while (yearIdx < LUNAR_INFO.size) {
            val yd = yearDays(LUNAR_INFO[yearIdx])
            if (offset < yd) break
            offset -= yd
            yearIdx++
        }
        if (yearIdx >= LUNAR_INFO.size) return null

        val lunarYear = MIN_YEAR + yearIdx
        val code = LUNAR_INFO[yearIdx]
        val leapMonth = code and 0xF

        for (m in 1..12) {
            val md = monthDays(code, m)
            if (offset < md) {
                val day = offset + 1
                val fest = resolveFestival(date, m, day, false, md)
                return LunarDate(lunarYear, m, day, false, fest)
            }
            offset -= md
            if (leapMonth == m) {
                val lmd = leapDays(code)
                if (offset < lmd) {
                    val day = offset + 1
                    val fest = resolveSolarFestival(date)
                    return LunarDate(lunarYear, m, day, true, fest)
                }
                offset -= lmd
            }
        }
        return null
    }

    private fun resolveFestival(
        solar: LocalDate,
        month: Int,
        day: Int,
        isLeap: Boolean,
        monthDaysCount: Int
    ): String? {
        if (!isLeap) {
            when {
                month == 1 && day == 1 -> return "春节"
                month == 1 && day == 15 -> return "元宵"
                month == 5 && day == 5 -> return "端午"
                month == 7 && day == 7 -> return "七夕"
                month == 8 && day == 15 -> return "中秋"
                month == 9 && day == 9 -> return "重阳"
                month == 12 && day == monthDaysCount -> return "除夕"
            }
        }
        return resolveSolarFestival(solar)
    }

    private fun resolveSolarFestival(solar: LocalDate): String? {
        if (solar.monthValue == 4) {
            // 21世纪清明节精确公式：[Y*0.2422 + 4.81] - [(Y-1)/4]
            val y = solar.year % 100
            val qingmingDay = ((y * 0.2422 + 4.81).toInt()) - ((y - 1) / 4)
            if (solar.dayOfMonth == qingmingDay) return "清明"
        }
        return when {
            solar.monthValue == 1 && solar.dayOfMonth == 1 -> "元旦"
            solar.monthValue == 5 && solar.dayOfMonth == 1 -> "劳动节"
            solar.monthValue == 10 && solar.dayOfMonth == 1 -> "国庆"
            else -> null
        }
    }

    private fun yearDays(code: Int): Int {
        var sum = 348
        for (i in 0 until 12) {
            if ((code and (0x8000 shr i)) != 0) sum++
        }
        return sum + leapDays(code)
    }

    private fun monthDays(code: Int, month: Int): Int =
        if ((code and (0x8000 shr (month - 1))) != 0) 30 else 29

    private fun leapDays(code: Int): Int =
        if ((code and 0xF) == 0) 0 else if ((code and 0x10000) != 0) 30 else 29
}
