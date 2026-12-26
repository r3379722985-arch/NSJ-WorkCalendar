package com.nsj.workcalendar.guard.data

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter

object TextRuleParser {

    private const val DATE_PATTERN =
        "(?<!\\d)(?:(?:\\d{4})[/.-])?(\\d{1,2})(?:[/.-]|月)(\\d{1,2})日?(?!\\d)"

    private val swapRegex = Regex(
        "$DATE_PATTERN\\s*(?:->|→|=>|调至|换)\\s*$DATE_PATTERN"
    )
    private val rangeRegex = Regex(
        "$DATE_PATTERN\\s*[-~至到]\\s*$DATE_PATTERN"
    )
    private val singleDateRegex = Regex(DATE_PATTERN)
    private val rangeConnectorSpacesRegex = Regex("\\s*([-~至到])\\s*")

    fun parse(
        year: Int,
        title: String,
        rawRules: String,
        statutoryInput: String
    ): Pair<YearCalendar, String> {
        val overrides = LinkedHashMap<String, DayOverride>()
        val fmt = DateTimeFormatter.ISO_LOCAL_DATE

        // 1. 解析逐行调休、顺延/额外休息日
        rawRules.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach { line ->
                val swapMatches = swapRegex.findAll(line).toList()
                if (swapMatches.isNotEmpty()) {
                    swapMatches.forEach { m ->
                        val (m1, d1, m2, d2) = m.destructured
                        val workDate = safeDate(year, m1.toInt(), d1.toInt())
                        val restDate = safeDate(year, m2.toInt(), d2.toInt())
                        if (workDate != null && restDate != null) {
                            val workStr = String.format("%02d/%02d", workDate.monthValue, workDate.dayOfMonth)
                            val restStr = String.format("%02d/%02d", restDate.monthValue, restDate.dayOfMonth)
                            overrides[workDate.format(fmt)] = DayOverride(
                                DayType.COMPENSATORY_WORK,
                                "调休补班(调至$restStr)"
                            )
                            overrides[restDate.format(fmt)] = DayOverride(
                                DayType.REST_DAY,
                                "调休放假(${workStr}补班)"
                            )
                        }
                    }
                } else if (line.contains("带薪")) {
                    // 带薪休假文本行按需求保持普通工作日，避免误跳过闹钟
                } else if (
                    line.contains("补班") || line.contains("调班") || line.contains("上班")
                ) {
                    // 严格按公司日历规则解析独立补班日，不自动叠加全国安排补班
                    parseDatesAndRanges(year, line).forEach { dt ->
                        overrides[dt.format(fmt)] = DayOverride(DayType.COMPENSATORY_WORK, "公司安排补班")
                    }
                } else if (
                    line.contains("顺延") || line.contains("休日") ||
                    line.contains("放假") || line.contains("休假")
                ) {
                    val note = if (line.contains("顺延")) "节假日顺延休日" else "额外休息日"
                    parseDatesAndRanges(year, line).forEach { dt ->
                        overrides[dt.format(fmt)] = DayOverride(DayType.REST_DAY, note)
                    }
                }
            }

        // 2. 解析法定节假日（最高优先级，覆盖其他标记）
        val normalizedStatutory = rangeConnectorSpacesRegex.replace(statutoryInput) { it.groupValues[1] }
        normalizedStatutory
            .split(',', '，', ';', '；', '、', '\n', ' ', '\t')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach { token ->
                val rm = rangeRegex.matchEntire(token)
                if (rm != null) {
                    val (m1, d1, m2, d2) = rm.destructured
                    val start = safeDate(year, m1.toInt(), d1.toInt())
                    val end = safeDate(year, m2.toInt(), d2.toInt())
                    if (start != null && end != null && !end.isBefore(start)) {
                        var cur: LocalDate = start
                        while (!cur.isAfter(end)) {
                            overrides[cur.format(fmt)] = DayOverride(DayType.STATUTORY_HOLIDAY, "国家法定休假")
                            cur = cur.plusDays(1)
                        }
                    }
                } else {
                    val sm = singleDateRegex.matchEntire(token)
                    if (sm != null) {
                        val (m, d) = sm.destructured
                        safeDate(year, m.toInt(), d.toInt())?.let { dt ->
                            overrides[dt.format(fmt)] = DayOverride(DayType.STATUTORY_HOLIDAY, "国家法定休假")
                        }
                    }
                }
            }

        val finalTitle = title.ifBlank { "${year}年工作日历" }
        val cal = YearCalendar(year, finalTitle, overrides)

        // 3. 统计全年工作日/休息日
        var workDays = 0
        var restDays = 0
        var statCount = 0
        var compCount = 0
        var cursor = LocalDate.of(year, 1, 1)
        val endOfYear = LocalDate.of(year, 12, 31)
        while (!cursor.isAfter(endOfYear)) {
            val ov = overrides[cursor.format(fmt)]
            val type = ov?.type ?: if (cursor.dayOfWeek == DayOfWeek.SATURDAY || cursor.dayOfWeek == DayOfWeek.SUNDAY) {
                DayType.REST_DAY
            } else {
                DayType.WORKDAY
            }
            if (type.isWorkingDay) workDays++ else restDays++
            when (type) {
                DayType.STATUTORY_HOLIDAY -> statCount++
                DayType.COMPENSATORY_WORK -> compCount++
                else -> Unit
            }
            cursor = cursor.plusDays(1)
        }

        val summary = buildString {
            append("日历：").append(finalTitle).append("\n")
            append("统计：工作日 ").append(workDays).append(" 天 · 休息日 ").append(restDays).append(" 天\n")
            append("明细：法定假 ").append(statCount).append(" 天 / 调休补班 ").append(compCount)
                .append(" 天（共解析 ").append(overrides.size).append(" 条特殊日期）")
        }

        return cal to summary
    }

    private fun parseDatesAndRanges(year: Int, line: String): List<LocalDate> {
        val result = LinkedHashSet<LocalDate>()
        var remaining = line
        rangeRegex.findAll(line).forEach { rm ->
            val (m1, d1, m2, d2) = rm.destructured
            val start = safeDate(year, m1.toInt(), d1.toInt())
            val end = safeDate(year, m2.toInt(), d2.toInt())
            if (start != null && end != null && !end.isBefore(start)) {
                var cur: LocalDate = start
                while (!cur.isAfter(end)) {
                    result.add(cur)
                    cur = cur.plusDays(1)
                }
                remaining = remaining.replace(rm.value, " ")
            }
        }
        singleDateRegex.findAll(remaining).forEach { sm ->
            val (m, d) = sm.destructured
            safeDate(year, m.toInt(), d.toInt())?.let { result.add(it) }
        }
        return result.toList()
    }

    private fun safeDate(year: Int, month: Int, day: Int): LocalDate? =
        try {
            LocalDate.of(year, month, day)
        } catch (_: Exception) {
            null
        }
}
