package com.nsj.workcalendar.guard

import com.nsj.workcalendar.guard.data.DayType
import com.nsj.workcalendar.guard.data.TextRuleParser
import com.nsj.workcalendar.guard.data.WorkLifeAnalytics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalTime

class TextRuleParserFixTest {

    private fun parseTypes(
        year: Int = 2026,
        rules: String = "",
        statutory: String = ""
    ): Map<String, DayType> {
        val (cal, _) = TextRuleParser.parse(year, "", rules, statutory)
        return cal.overrides.mapValues { it.value.type }
    }

    // ==================== Bug 1：同行既有放假又有补班 ====================

    @Test
    fun bug1_sameLineRestAndCompWork() {
        assertEquals(
            mapOf(
                "2026-10-01" to DayType.REST_DAY,
                "2026-10-10" to DayType.COMPENSATORY_WORK
            ),
            parseTypes(rules = "10/1 放假，10/10 补班")
        )

        assertEquals(
            mapOf(
                "2026-10-01" to DayType.REST_DAY,
                "2026-10-10" to DayType.COMPENSATORY_WORK
            ),
            parseTypes(rules = "10/10 补班，10/1 放假")
        )

        assertEquals(
            mapOf(
                "2026-10-01" to DayType.REST_DAY,
                "2026-10-10" to DayType.COMPENSATORY_WORK
            ),
            parseTypes(rules = "10月1日放假，10月10日补班")
        )

        assertEquals(
            mapOf(
                "2026-10-01" to DayType.REST_DAY,
                "2026-10-10" to DayType.COMPENSATORY_WORK
            ),
            parseTypes(rules = "10/1 放假；10/10 上班")
        )

        assertEquals(
            mapOf(
                "2026-09-20" to DayType.COMPENSATORY_WORK,
                "2026-10-01" to DayType.REST_DAY
            ),
            parseTypes(rules = "9/20 补班, 10/1 放假")
        )

        assertEquals(
            mapOf(
                "2026-10-01" to DayType.REST_DAY,
                "2026-10-02" to DayType.REST_DAY,
                "2026-10-03" to DayType.REST_DAY,
                "2026-10-10" to DayType.COMPENSATORY_WORK
            ),
            parseTypes(rules = "10/1-10/3 放假，10/10 补班")
        )

        assertEquals(
            mapOf(
                "2026-10-01" to DayType.REST_DAY,
                "2026-10-02" to DayType.REST_DAY,
                "2026-10-03" to DayType.REST_DAY,
                "2026-10-10" to DayType.COMPENSATORY_WORK
            ),
            parseTypes(rules = "10月1日-3日放假，10月10日补班")
        )

        assertEquals(
            mapOf(
                "2026-10-01" to DayType.REST_DAY,
                "2026-10-02" to DayType.REST_DAY,
                "2026-10-10" to DayType.COMPENSATORY_WORK
            ),
            parseTypes(rules = "放假：10/1、10/2；补班：10/10")
        )
    }

    // ==================== Bug 1 延伸：同行逗号/分号续写无关键词日期继承 ====================

    @Test
    fun bug1_commaAndSemicolonContinuationInheritance() {
        assertEquals(
            mapOf(
                "2026-10-01" to DayType.REST_DAY,
                "2026-10-02" to DayType.REST_DAY
            ),
            parseTypes(rules = "10/1 放假，10/2")
        )

        assertEquals(
            mapOf(
                "2026-10-10" to DayType.COMPENSATORY_WORK,
                "2026-10-11" to DayType.COMPENSATORY_WORK
            ),
            parseTypes(rules = "10/10 补班，10/11")
        )

        assertEquals(
            mapOf(
                "2026-10-01" to DayType.REST_DAY,
                "2026-10-02" to DayType.REST_DAY
            ),
            parseTypes(rules = "放假：10/1；10/2")
        )

        assertEquals(
            mapOf(
                "2026-10-01" to DayType.REST_DAY,
                "2026-10-02" to DayType.REST_DAY
            ),
            parseTypes(rules = "10/1；10/2 放假")
        )

        assertEquals(
            mapOf(
                "2026-10-01" to DayType.REST_DAY,
                "2026-10-02" to DayType.REST_DAY,
                "2026-10-03" to DayType.REST_DAY
            ),
            parseTypes(rules = "10/1 放假，10/2；10/3")
        )

        assertEquals(
            mapOf(
                "2026-10-01" to DayType.REST_DAY,
                "2026-10-02" to DayType.REST_DAY,
                "2026-10-03" to DayType.REST_DAY
            ),
            parseTypes(rules = "放假：10/1；10/2，10/3")
        )

        assertEquals(
            mapOf(
                "2026-10-01" to DayType.REST_DAY,
                "2026-10-02" to DayType.REST_DAY,
                "2026-10-03" to DayType.REST_DAY
            ),
            parseTypes(rules = "10/1，10/2；10/3 放假")
        )

        // 逗号绑定优先于分号，同行混写不同关键词不串扰
        assertEquals(
            mapOf(
                "2026-10-01" to DayType.REST_DAY,
                "2026-10-02" to DayType.REST_DAY,
                "2026-10-10" to DayType.COMPENSATORY_WORK
            ),
            parseTypes(rules = "10/1 放假，10/2；10/10 补班")
        )

        assertEquals(
            mapOf(
                "2026-10-01" to DayType.REST_DAY,
                "2026-10-02" to DayType.COMPENSATORY_WORK,
                "2026-10-10" to DayType.COMPENSATORY_WORK
            ),
            parseTypes(rules = "10/1 放假；10/2，10/10 补班")
        )

        // 带薪与否定分段必须阻断误继承
        assertEquals(
            mapOf("2026-08-12" to DayType.REST_DAY),
            parseTypes(rules = "8/10 带薪休假，8/12 放假")
        )
        assertTrue(parseTypes(rules = "8/10 带薪休假，8/11").isEmpty())
        assertTrue(parseTypes(rules = "10/1 不放假，10/2").isEmpty())
        assertTrue(parseTypes(rules = "10/1 不放假；10/2").isEmpty())
        assertEquals(
            mapOf("2026-10-01" to DayType.REST_DAY),
            parseTypes(rules = "10/1 放假；10/2 不放假；10/3")
        )
        assertEquals(
            mapOf("2026-10-01" to DayType.REST_DAY),
            parseTypes(rules = "10/1 放假，10/2，10/3 不放假")
        )
    }

    // ==================== Bug 2：否定表述（不放假/非调休/取消补班等） ====================

    @Test
    fun bug2_negationShouldNotCreateOverrides() {
        assertTrue(parseTypes(rules = "不放假 10/1").isEmpty())
        assertTrue(parseTypes(rules = "10/1 不放假").isEmpty())
        assertTrue(parseTypes(rules = "10/1 不休假").isEmpty())
        assertTrue(parseTypes(rules = "10/1 不补班").isEmpty())
        assertTrue(parseTypes(rules = "10/1 不上班").isEmpty())
        assertTrue(parseTypes(rules = "10/1 取消补班").isEmpty())
        assertTrue(parseTypes(rules = "10/1 非调休").isEmpty())
        assertTrue(parseTypes(rules = "10/1 非调休补班").isEmpty())
        assertTrue(parseTypes(rules = "10/1 不再放假").isEmpty())
        assertTrue(parseTypes(rules = "非调休 9/20 -> 10/1").isEmpty())
        assertTrue(parseTypes(rules = "9/20 -> 10/1 取消调休").isEmpty())

        assertEquals(
            mapOf("2026-10-02" to DayType.REST_DAY),
            parseTypes(rules = "10/1 非调休，10/2 放假")
        )
        assertEquals(
            mapOf("2026-10-01" to DayType.REST_DAY),
            parseTypes(rules = "放假：10/1，10/2 非调休")
        )
        assertEquals(
            mapOf("2026-10-01" to DayType.REST_DAY),
            parseTypes(rules = "10/1 放假，10/10 取消补班")
        )
    }

    // ==================== Bug 3：省略月份的日期区间 ====================

    @Test
    fun bug3_omittedEndMonthRanges() {
        val oct1to3Rest = mapOf(
            "2026-10-01" to DayType.REST_DAY,
            "2026-10-02" to DayType.REST_DAY,
            "2026-10-03" to DayType.REST_DAY
        )
        val oct1to7Rest = (1..7).associate { d ->
            String.format("2026-10-%02d", d) to DayType.REST_DAY
        }
        val oct1to7Stat = (1..7).associate { d ->
            String.format("2026-10-%02d", d) to DayType.STATUTORY_HOLIDAY
        }
        val oct1to3Stat = (1..3).associate { d ->
            String.format("2026-10-%02d", d) to DayType.STATUTORY_HOLIDAY
        }

        assertEquals(oct1to3Rest, parseTypes(rules = "10月1日-3日 放假"))
        assertEquals(oct1to7Rest, parseTypes(rules = "10月1日至7日 放假"))
        assertEquals(oct1to3Rest, parseTypes(rules = "10月1日至3日 放假"))
        assertEquals(oct1to3Rest, parseTypes(rules = "10/1-3 放假"))
        assertEquals(oct1to3Rest, parseTypes(rules = "10月1日~3日 放假"))
        assertEquals(oct1to3Rest, parseTypes(rules = "10月1日～3日 放假"))
        assertEquals(oct1to7Stat, parseTypes(statutory = "10月1日至7日"))
        assertEquals(oct1to3Stat, parseTypes(statutory = "10/1-3"))
    }

    // ==================== Bug 4：跨年区间与跨年/远距离调休 ====================

    @Test
    fun bug4_crossYearRangesAndSwap() {
        val r1 = parseTypes(year = 2026, rules = "12月31日-1月2日 放假")
        assertEquals(DayType.REST_DAY, r1["2026-12-31"])
        assertNull(r1["2026-01-02"])

        val s1 = parseTypes(year = 2026, statutory = "12/31-1/2")
        assertEquals(DayType.STATUTORY_HOLIDAY, s1["2026-12-31"])
        assertNull(s1["2026-01-02"])

        val s2 = parseTypes(year = 2026, statutory = "12月31日-1月2日")
        assertEquals(DayType.STATUTORY_HOLIDAY, s2["2026-12-31"])
        assertNull(s2["2026-01-02"])

        val r2 = parseTypes(year = 2027, rules = "2026/12/31-2027/1/2 放假")
        assertEquals(DayType.REST_DAY, r2["2027-01-01"])
        assertEquals(DayType.REST_DAY, r2["2027-01-02"])
        assertNull(r2["2027-12-31"])

        // 真正跨年调休（12月 -> 次年1月）：不写入本年 1 月
        val swapCrossYear = parseTypes(year = 2026, rules = "12/31 -> 1/2")
        assertEquals(DayType.COMPENSATORY_WORK, swapCrossYear["2026-12-31"])
        assertNull(swapCrossYear["2026-01-02"])

        // 同年远距离调休：两个日期都必须保留在 2026 年
        assertEquals(
            mapOf(
                "2026-01-02" to DayType.COMPENSATORY_WORK,
                "2026-12-31" to DayType.REST_DAY
            ),
            parseTypes(year = 2026, rules = "1/2 -> 12/31")
        )
        assertEquals(
            mapOf(
                "2026-03-01" to DayType.COMPENSATORY_WORK,
                "2026-12-31" to DayType.REST_DAY
            ),
            parseTypes(year = 2026, rules = "3/1 -> 12/31")
        )
        assertEquals(
            mapOf(
                "2026-10-01" to DayType.COMPENSATORY_WORK,
                "2026-03-01" to DayType.REST_DAY
            ),
            parseTypes(year = 2026, rules = "10/1 -> 3/1")
        )
        assertEquals(
            mapOf(
                "2026-02-01" to DayType.COMPENSATORY_WORK,
                "2026-10-01" to DayType.REST_DAY
            ),
            parseTypes(year = 2026, rules = "2/1 -> 10/1")
        )
    }

    // ==================== Bug 5：小数不能误判为日期 ====================

    @Test
    fun bug5_decimalsMustNotMatchAsDates() {
        assertTrue(parseTypes(rules = "1.5 放假").isEmpty())
        assertTrue(parseTypes(rules = "2.5 放假").isEmpty())
        assertTrue(parseTypes(rules = "7.5 放假").isEmpty())

        assertEquals(
            mapOf("2026-10-01" to DayType.REST_DAY),
            parseTypes(year = 2026, rules = "2026.10.1 放假")
        )
        assertEquals(
            mapOf("2026-10-01" to DayType.REST_DAY),
            parseTypes(year = 2026, rules = "10.1日 放假")
        )
        assertEquals(
            mapOf("2026-10-01" to DayType.REST_DAY),
            parseTypes(year = 2026, rules = "10.1号 放假")
        )
    }

    // ==================== Bug 6 & Bug 7：显式年份与法定假“年”字 ====================

    @Test
    fun bug6And7_explicitYearAndStatutoryChineseYear() {
        val r1 = parseTypes(year = 2027, rules = "2026/12/31 放假")
        assertNull(r1["2027-12-31"])

        val r2 = parseTypes(year = 2027, rules = "2026年12月31日 放假")
        assertNull(r2["2027-12-31"])

        val oct1to7Stat = (1..7).associate { d ->
            String.format("2026-10-%02d", d) to DayType.STATUTORY_HOLIDAY
        }
        assertEquals(oct1to7Stat, parseTypes(year = 2026, statutory = "2026年10月1日-10月7日"))
        assertEquals(
            mapOf("2026-10-01" to DayType.STATUTORY_HOLIDAY),
            parseTypes(year = 2026, statutory = "2026年10月1日")
        )

        val wrongYearStat = parseTypes(year = 2027, statutory = "2026年10月1日")
        assertNull(wrongYearStat["2027-10-01"])
    }

    // ==================== 回归用例：必须保持不变 ====================

    @Test
    fun regression_existingValidFormatsUnchanged() {
        assertEquals(
            mapOf("2026-10-10" to DayType.COMPENSATORY_WORK),
            parseTypes(rules = "10/10 补班")
        )
        assertEquals(
            mapOf("2026-10-10" to DayType.COMPENSATORY_WORK),
            parseTypes(rules = "10月10日补班")
        )

        val oct1to7Rest = (1..7).associate { d ->
            String.format("2026-10-%02d", d) to DayType.REST_DAY
        }
        val oct1to3Rest = (1..3).associate { d ->
            String.format("2026-10-%02d", d) to DayType.REST_DAY
        }
        val oct1to7Stat = (1..7).associate { d ->
            String.format("2026-10-%02d", d) to DayType.STATUTORY_HOLIDAY
        }

        assertEquals(oct1to7Rest, parseTypes(rules = "10月1日-10月7日 放假"))
        assertEquals(oct1to7Rest, parseTypes(rules = "10/1-10/7 放假"))
        assertEquals(oct1to3Rest, parseTypes(rules = "10月1日-10月3日 放假"))
        assertEquals(oct1to3Rest, parseTypes(rules = "10/1、10/2、10/3 放假"))
        assertEquals(
            mapOf(
                "2026-10-01" to DayType.REST_DAY,
                "2026-10-10" to DayType.COMPENSATORY_WORK
            ),
            parseTypes(rules = "10/1 放假\n10/10 补班")
        )

        assertEquals(oct1to7Stat, parseTypes(statutory = "10月1日-10月7日"))
        assertEquals(oct1to7Stat, parseTypes(statutory = "10/1-10/7"))
        assertEquals(oct1to7Stat, parseTypes(statutory = "10/1 - 10/7"))
        assertEquals(oct1to7Stat, parseTypes(statutory = "2026-10-01~2026-10-07"))

        assertEquals(
            mapOf(
                "2026-09-20" to DayType.COMPENSATORY_WORK,
                "2026-10-01" to DayType.REST_DAY
            ),
            parseTypes(rules = "9/20 -> 10/1")
        )
        assertEquals(
            mapOf(
                "2026-09-20" to DayType.COMPENSATORY_WORK,
                "2026-10-10" to DayType.REST_DAY
            ),
            parseTypes(rules = "9月20日调至10月10日")
        )
        assertEquals(
            mapOf(
                "2026-01-08" to DayType.COMPENSATORY_WORK,
                "2026-01-03" to DayType.REST_DAY
            ),
            parseTypes(rules = "01/08→01/03")
        )

        assertTrue(parseTypes(rules = "2月30日 放假").isEmpty())

        assertEquals(
            mapOf("2026-10-01" to DayType.STATUTORY_HOLIDAY),
            parseTypes(rules = "10/1 补班", statutory = "10/1")
        )

        assertTrue(parseTypes(rules = "08/10-08/11（使用带薪休假）").isEmpty())

        val (postponedCal, _) = TextRuleParser.parse(2026, "", "02/01 顺延休日", "")
        assertEquals(DayType.REST_DAY, postponedCal.overrides["2026-02-01"]?.type)
        assertEquals("节假日顺延休日", postponedCal.overrides["2026-02-01"]?.note)

        val (compCal, _) = TextRuleParser.parse(2026, "", "9/24 补班", "")
        assertEquals(1, compCal.overrides.size)
        assertEquals(DayType.COMPENSATORY_WORK, compCal.overrides["2026-09-24"]?.type)
        assertEquals("公司安排补班", compCal.overrides["2026-09-24"]?.note)
    }

    // ==================== 极端输入、异常格式与幂等性 ====================

    @Test
    fun edgeCases_emptyMalformedReversedAndIdempotency() {
        val (emptyCal, emptySummary) = TextRuleParser.parse(2026, "  ", " \n\t ", " , ， ; ； 、 ")
        assertEquals("2026年工作日历", emptyCal.title)
        assertTrue(emptyCal.overrides.isEmpty())
        assertTrue(emptySummary.contains("共解析 0 条特殊日期"))

        assertTrue(parseTypes(rules = ";;;,,,。。。---~~~->→=>").isEmpty())
        assertTrue(parseTypes(rules = "10/5-10/1 放假").isEmpty())
        assertTrue(parseTypes(year = 2026, rules = "2027/1/2-2026/12/31 放假").isEmpty())
        assertTrue(parseTypes(year = 2026, rules = "2/29 放假").isEmpty())
        assertEquals(
            mapOf("2024-02-29" to DayType.REST_DAY),
            parseTypes(year = 2024, rules = "2/29 放假")
        )

        // 幂等性校验
        val sampleRules = "10/1-3 放假，10/10 补班\n1/2 -> 12/31\n10/5 非调休\n10/6 放假，10/7；10/8"
        val sampleStatutory = "2026年10月1日-10月3日。"
        val first = TextRuleParser.parse(2026, "公司日历", sampleRules, sampleStatutory)
        val second = TextRuleParser.parse(2026, "公司日历", sampleRules, sampleStatutory)
        assertEquals(first, second)
    }

    // ==================== 次要 A：跨夜班下班进度 ====================

    @Test
    fun secondaryA_overnightAndRegularShiftProgress() {
        val start = LocalTime.of(22, 0)
        val end = LocalTime.of(6, 0)

        val at2300 = WorkLifeAnalytics.computeOffWorkProgress(true, LocalTime.of(23, 0), start, end)
        assertTrue(at2300.isDuringShift)
        assertEquals(12, at2300.progressPercent)
        assertEquals("距下班还剩 7 小时 0 分", at2300.statusText)

        val at0200 = WorkLifeAnalytics.computeOffWorkProgress(true, LocalTime.of(2, 0), start, end)
        assertTrue(at0200.isDuringShift)
        assertEquals(50, at0200.progressPercent)
        assertEquals("距下班还剩 4 小时 0 分", at0200.statusText)

        val at0559 = WorkLifeAnalytics.computeOffWorkProgress(true, LocalTime.of(5, 59), start, end)
        assertTrue(at0559.isDuringShift)
        assertEquals(99, at0559.progressPercent)
        assertEquals("距下班还剩 1 分钟", at0559.statusText)

        val at2200 = WorkLifeAnalytics.computeOffWorkProgress(true, LocalTime.of(22, 0), start, end)
        assertTrue(at2200.isDuringShift)
        assertEquals(1, at2200.progressPercent)

        val at0600 = WorkLifeAnalytics.computeOffWorkProgress(true, LocalTime.of(6, 0), start, end)
        assertFalse(at0600.isDuringShift)
        assertEquals(100, at0600.progressPercent)
        assertEquals("今日已到下班时间", at0600.statusText)

        val at1200 = WorkLifeAnalytics.computeOffWorkProgress(true, LocalTime.of(12, 0), start, end)
        assertFalse(at1200.isDuringShift)
        assertEquals(0, at1200.progressPercent)
        assertEquals("距上班还有 10 小时 0 分", at1200.statusText)

        // 不跨天常规班次与休息日保持不变
        val regular = WorkLifeAnalytics.computeOffWorkProgress(
            isWorkday = true,
            now = LocalTime.of(12, 15),
            shiftStart = LocalTime.of(8, 0),
            shiftEnd = LocalTime.of(16, 30)
        )
        assertTrue(regular.isDuringShift)
        assertEquals(50, regular.progressPercent)
        assertEquals("距下班还剩 4 小时 15 分", regular.statusText)

        val rest = WorkLifeAnalytics.computeOffWorkProgress(
            isWorkday = false,
            now = LocalTime.of(12, 15),
            shiftStart = LocalTime.of(8, 0),
            shiftEnd = LocalTime.of(16, 30)
        )
        assertFalse(rest.isWorkday)
        assertFalse(rest.isDuringShift)
        assertEquals("今日休息", rest.statusText)
    }

    // ==================== 次要 B：加班小时容错解析 ====================

    @Test
    fun secondaryB_parseOvertimeHours() {
        assertEquals(2.5f, WorkLifeAnalytics.parseOvertimeHours("2,5"), 0.0001f)
        assertEquals(2.5f, WorkLifeAnalytics.parseOvertimeHours("２.５"), 0.0001f)
        assertEquals(2.0f, WorkLifeAnalytics.parseOvertimeHours("2小时"), 0.0001f)
        assertEquals(2.5f, WorkLifeAnalytics.parseOvertimeHours("2.5"), 0.0001f)
        assertEquals(0f, WorkLifeAnalytics.parseOvertimeHours(""), 0.0001f)
        assertEquals(0f, WorkLifeAnalytics.parseOvertimeHours(null), 0.0001f)
        assertEquals(0f, WorkLifeAnalytics.parseOvertimeHours("abc"), 0.0001f)
        assertEquals(0f, WorkLifeAnalytics.parseOvertimeHours("-1"), 0.0001f)
        assertEquals(0f, WorkLifeAnalytics.parseOvertimeHours("－2.5"), 0.0001f)
        assertEquals(0f, WorkLifeAnalytics.parseOvertimeHours("9999999999999999999999999999999999999999"), 0.0001f)
    }
}
