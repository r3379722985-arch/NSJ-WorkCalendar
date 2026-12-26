package com.nsj.workcalendar.guard.data

/**
 * 2026年默认法定节假日与调休安排（纯离线内置，避免2026年日历为空）。
 */
object Default2026Calendar {

    fun create(): YearCalendar {
        val map = LinkedHashMap<String, DayOverride>()

        fun addRange(month: Int, startDay: Int, endDay: Int, type: DayType, note: String) {
            for (d in startDay..endDay) {
                val key = String.format("2026-%02d-%02d", month, d)
                map[key] = DayOverride(type, note)
            }
        }

        fun addOne(month: Int, day: Int, type: DayType, note: String) {
            val key = String.format("2026-%02d-%02d", month, day)
            map[key] = DayOverride(type, note)
        }

        // 元旦：1月1日-3日放假，1月4日(周日)补班
        addOne(1, 1, DayType.STATUTORY_HOLIDAY, "元旦")
        addRange(1, 2, 3, DayType.REST_DAY, "元旦调休")
        addOne(1, 4, DayType.COMPENSATORY_WORK, "元旦补班")

        // 春节：2月15日-23日放假（2/16除夕-2/19初三法定），2月14日(周六)、2月28日(周六)补班
        addOne(2, 14, DayType.COMPENSATORY_WORK, "春节补班")
        addOne(2, 15, DayType.REST_DAY, "春节调休")
        addRange(2, 16, 19, DayType.STATUTORY_HOLIDAY, "春节")
        addRange(2, 20, 23, DayType.REST_DAY, "春节调休")
        addOne(2, 28, DayType.COMPENSATORY_WORK, "春节补班")

        // 清明节：4月4日-6日放假（4/5清明法定）
        addOne(4, 4, DayType.REST_DAY, "清明调休")
        addOne(4, 5, DayType.STATUTORY_HOLIDAY, "清明节")
        addOne(4, 6, DayType.REST_DAY, "清明调休")

        // 劳动节：5月1日-5日放假（5/1-5/2法定），5月9日(周六)补班
        addRange(5, 1, 2, DayType.STATUTORY_HOLIDAY, "劳动节")
        addRange(5, 3, 5, DayType.REST_DAY, "劳动节调休")
        addOne(5, 9, DayType.COMPENSATORY_WORK, "劳动节补班")

        // 端午节：6月19日-21日放假（6/19法定）
        addOne(6, 19, DayType.STATUTORY_HOLIDAY, "端午节")
        addRange(6, 20, 21, DayType.REST_DAY, "端午调休")

        // 中秋节：9月25日-27日放假（9/25法定）
        addOne(9, 25, DayType.STATUTORY_HOLIDAY, "中秋节")
        addRange(9, 26, 27, DayType.REST_DAY, "中秋调休")

        // 国庆节：10月1日-7日放假（10/1-10/3法定），9月20日(周日)、10月10日(周六)补班
        addOne(9, 20, DayType.COMPENSATORY_WORK, "国庆补班")
        addRange(10, 1, 3, DayType.STATUTORY_HOLIDAY, "国庆节")
        addRange(10, 4, 7, DayType.REST_DAY, "国庆调休")
        addOne(10, 10, DayType.COMPENSATORY_WORK, "国庆补班")

        return YearCalendar(
            year = 2026,
            title = "2026年默认工作日历",
            overrides = map
        )
    }
}
