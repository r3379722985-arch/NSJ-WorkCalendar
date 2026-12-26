package com.nsj.workcalendar.guard

import com.nsj.workcalendar.guard.data.AlarmRepeatMode
import com.nsj.workcalendar.guard.data.BackupManager
import com.nsj.workcalendar.guard.data.CalendarRepository
import com.nsj.workcalendar.guard.data.DayOverride
import com.nsj.workcalendar.guard.data.DayType
import com.nsj.workcalendar.guard.data.Default2026Calendar
import com.nsj.workcalendar.guard.data.Default2027Calendar
import com.nsj.workcalendar.guard.data.WorkLifeAnalytics
import com.nsj.workcalendar.guard.data.LeaveType
import com.nsj.workcalendar.guard.data.LunarCalendar
import com.nsj.workcalendar.guard.data.PunchHistoryStore
import com.nsj.workcalendar.guard.data.TextRuleParser
import com.nsj.workcalendar.guard.data.WorkAlarm
import com.nsj.workcalendar.guard.data.YearCalendar
import com.nsj.workcalendar.guard.guard.ClockStateStore
import com.nsj.workcalendar.guard.guard.GuardAlarmReceiver
import com.nsj.workcalendar.guard.guard.UsageStatsChecker
import com.nsj.workcalendar.guard.guard.WorkdayResolver
import com.nsj.workcalendar.guard.widget.WidgetStylePrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth

class CalendarAndGuardUnitTest {

    @Test
    fun default2027Calendar_hasExpectedWorkAndRestCountsAndKeyDates() {
        val cal = Default2027Calendar.create()
        assertEquals(2027, cal.year)

        val (workDays, restDays) = CalendarRepository.computeYearStats(2027, cal)
        assertEquals(365, workDays + restDays)
        // 含 3 个全国安排周日补班 (01-31/02-14/09-26) + 2 天推荐带薪假按正常工作日计 = 251 工 / 114 休
        assertEquals(251, workDays)
        assertEquals(114, restDays)

        val newYear = CalendarRepository.resolveDayInfo(LocalDate.of(2027, 1, 1), cal)
        assertEquals(DayType.STATUTORY_HOLIDAY, newYear.type)
        assertFalse(newYear.isEffectiveWorkingDay)
        assertEquals("元旦", newYear.note)

        val compSat = CalendarRepository.resolveDayInfo(LocalDate.of(2027, 1, 9), cal)
        assertEquals(DayType.COMPENSATORY_WORK, compSat.type)
        assertTrue(compSat.isEffectiveWorkingDay)

        val swapRestMon = CalendarRepository.resolveDayInfo(LocalDate.of(2027, 1, 4), cal)
        assertEquals(DayType.REST_DAY, swapRestMon.type)
        assertFalse(swapRestMon.isEffectiveWorkingDay)

        // 2027-08-12 / 08-13 已移除带薪假标签，直接作为普通工作日处理
        val aug12 = CalendarRepository.resolveDayInfo(LocalDate.of(2027, 8, 12), cal)
        assertEquals(DayType.WORKDAY, aug12.type)
        assertTrue(aug12.isEffectiveWorkingDay)
        // 老版本备份中的 PAID_LEAVE 编码平滑映射为 WORKDAY
        assertEquals(DayType.WORKDAY, DayType.fromCode("PAID_LEAVE"))
        // 3 个全国安排周日补班
        assertEquals(DayType.COMPENSATORY_WORK, CalendarRepository.resolveDayInfo(LocalDate.of(2027, 1, 31), cal).type)
        assertEquals(DayType.COMPENSATORY_WORK, CalendarRepository.resolveDayInfo(LocalDate.of(2027, 2, 14), cal).type)
        assertEquals(DayType.COMPENSATORY_WORK, CalendarRepository.resolveDayInfo(LocalDate.of(2027, 9, 26), cal).type)
    }

    @Test
    fun textRuleParser_parsesSwapsRangesPaidLeaveAndStatutory() {
        val (cal, summary) = TextRuleParser.parse(
            year = 2028,
            title = "NSJ 2028测试表",
            rawRules = """
                01/08→01/03
                05/06 调至 05/03
                08/10-08/11（使用带薪休假）
                02/01 顺延休日
            """.trimIndent(),
            statutoryInput = "01/01, 01/25-01/28, 10/01-10/03"
        )

        assertEquals(2028, cal.year)
        assertEquals("NSJ 2028测试表", cal.title)
        assertTrue(summary.contains("工作日"))

        assertEquals(DayType.STATUTORY_HOLIDAY, CalendarRepository.resolveDayInfo(LocalDate.of(2028, 1, 1), cal).type)
        assertEquals(DayType.STATUTORY_HOLIDAY, CalendarRepository.resolveDayInfo(LocalDate.of(2028, 1, 26), cal).type)
        assertEquals(DayType.COMPENSATORY_WORK, CalendarRepository.resolveDayInfo(LocalDate.of(2028, 1, 8), cal).type)
        assertEquals(DayType.REST_DAY, CalendarRepository.resolveDayInfo(LocalDate.of(2028, 1, 3), cal).type)
        assertEquals(DayType.COMPENSATORY_WORK, CalendarRepository.resolveDayInfo(LocalDate.of(2028, 5, 6), cal).type)
        assertEquals(DayType.REST_DAY, CalendarRepository.resolveDayInfo(LocalDate.of(2028, 5, 3), cal).type)
        // 带薪休假文本行不再生成带薪假标记，保持普通工作日
        assertEquals(DayType.WORKDAY, CalendarRepository.resolveDayInfo(LocalDate.of(2028, 8, 10), cal).type)
        assertEquals(DayType.WORKDAY, CalendarRepository.resolveDayInfo(LocalDate.of(2028, 8, 11), cal).type)
        assertEquals(DayType.REST_DAY, CalendarRepository.resolveDayInfo(LocalDate.of(2028, 2, 1), cal).type)
    }

    @Test
    fun workdayResolver_linksDirectlyWithInAppCalendarAndLeave() {
        val cal = Default2027Calendar.create()

        val satWork = WorkdayResolver.fromDayInfo(
            CalendarRepository.resolveDayInfo(LocalDate.of(2027, 1, 9), cal),
            cal
        )
        assertTrue(satWork.isWorkday)
        assertEquals("调休补班", satWork.label)

        val monRest = WorkdayResolver.fromDayInfo(
            CalendarRepository.resolveDayInfo(LocalDate.of(2027, 1, 4), cal),
            cal
        )
        assertFalse(monRest.isWorkday)
        assertEquals("休日休假", monRest.label)

        // 单日请假（如年假）应自动跳过工作日闹钟与打卡守护
        val overrides = cal.overrides.toMutableMap()
        overrides["2027-03-08"] = DayOverride(DayType.WORKDAY, "请年假", LeaveType.ANNUAL, 0f)
        val calWithLeave = cal.copy(overrides = overrides)
        val leaveDay = CalendarRepository.resolveDayInfo(LocalDate.of(2027, 3, 8), calWithLeave)
        assertFalse(leaveDay.isEffectiveWorkingDay)
        val workOnlyAlarm = WorkAlarm(1, 7, 0, "起床", true, AlarmRepeatMode.WORKDAYS_ONLY)
        val everyDayAlarm = WorkAlarm(2, 7, 0, "每天", true, AlarmRepeatMode.EVERY_DAY)
        assertFalse(CalendarRepository.matchesAlarmDay(workOnlyAlarm, leaveDay))
        assertTrue(CalendarRepository.matchesAlarmDay(everyDayAlarm, leaveDay))
        assertFalse(WorkdayResolver.fromDayInfo(leaveDay, calWithLeave).isWorkday)
    }

    @Test
    fun lunarCalendar_matchesKnownAstronomicalFestivals() {
        // 2026 年春节 2月17日，除夕 2月16日，端午 6月19日，中秋 9月25日
        val cny2026 = LunarCalendar.fromSolar(LocalDate.of(2026, 2, 17))
        assertNotNull(cny2026)
        assertEquals("春节", cny2026?.festival)
        assertEquals("除夕", LunarCalendar.fromSolar(LocalDate.of(2026, 2, 16))?.festival)
        assertEquals("端午", LunarCalendar.fromSolar(LocalDate.of(2026, 6, 19))?.festival)
        assertEquals("中秋", LunarCalendar.fromSolar(LocalDate.of(2026, 9, 25))?.festival)

        // 2027 年春节 2月6日，除夕 2月5日，清明 4月5日，中秋 9月15日
        assertEquals("春节", LunarCalendar.fromSolar(LocalDate.of(2027, 2, 6))?.festival)
        assertEquals("除夕", LunarCalendar.fromSolar(LocalDate.of(2027, 2, 5))?.festival)
        assertEquals("清明", LunarCalendar.fromSolar(LocalDate.of(2027, 4, 5))?.festival)
        assertEquals("中秋", LunarCalendar.fromSolar(LocalDate.of(2027, 9, 15))?.festival)
    }

    @Test
    fun punchHistory_computesAccurateMonthStatsAndCsvExport() {
        val cal = Default2027Calendar.create()
        val overrides = cal.overrides.toMutableMap()
        overrides["2027-03-01"] = DayOverride(DayType.WORKDAY, "项目上线", LeaveType.NONE, 2.5f)
        overrides["2027-03-02"] = DayOverride(DayType.WORKDAY, "休年假", LeaveType.ANNUAL, 0f)
        val calMod = cal.copy(overrides = overrides)

        val history = mapOf(
            "2027-03-01" to PunchHistoryStore.DailyPunch("07:55", "16:35"),
            "2027-03-03" to PunchHistoryStore.DailyPunch("08:00", "")
        )
        val stats = PunchHistoryStore.computeMonthStats(
            ym = YearMonth.of(2027, 3),
            yearCalendar = calMod,
            history = history,
            today = LocalDate.of(2027, 3, 4)
        )
        assertEquals(1, stats.fullPunchDays)
        assertEquals(1, stats.partialPunchDays)
        assertEquals(1, stats.missedPunchCount) // 3/3 漏下班卡；3/2 请假不计漏卡
        assertEquals(1, stats.leaveDays)
        assertEquals(2.5, stats.totalOvertimeHours, 0.01)
        assertTrue(stats.totalWorkHours > 8.6 && stats.totalWorkHours < 8.7)

        val csv = BackupManager.buildMonthCsv(YearMonth.of(2027, 3), calMod, history)
        assertTrue(csv.startsWith("\uFEFF日期,星期,农历,班休类型"))
        assertTrue(csv.contains("2027-03-01"))
        assertTrue(csv.contains("07:55"))
        assertTrue(csv.contains("2.5"))
        assertTrue(csv.contains("年假"))
    }

    @Test
    fun v10_companyCalendarImport_configurableDetectWindow_andUsageStatsPrimary() {
        // 1. 公司日历导入支持独立补班行，不自动叠加全国安排补班
        val (cal, _) = TextRuleParser.parse(
            year = 2028,
            title = "NSJ 2028公司日历",
            rawRules = """
                01/08→01/03
                09/24 补班
                02/01 顺延休日
            """.trimIndent(),
            statutoryInput = "01/01, 10/01-10/03"
        )
        assertEquals(DayType.COMPENSATORY_WORK, CalendarRepository.resolveDayInfo(LocalDate.of(2028, 9, 24), cal).type)
        assertEquals("公司安排补班", CalendarRepository.resolveDayInfo(LocalDate.of(2028, 9, 24), cal).note)
        assertEquals(DayType.COMPENSATORY_WORK, CalendarRepository.resolveDayInfo(LocalDate.of(2028, 1, 8), cal).type)
        assertEquals(DayType.REST_DAY, CalendarRepository.resolveDayInfo(LocalDate.of(2028, 1, 3), cal).type)
        // 未写入的普通周日不会被自动改成全国补班
        assertEquals(DayType.REST_DAY, CalendarRepository.resolveDayInfo(LocalDate.of(2028, 1, 30), cal).type)

        // 2. 默认上班/下班检测时段（7:29~7:58，16:29~16:40）与自定义可调检测时段计算
        val (mStart, mEnd) = UsageStatsChecker.computeWindowMinutes(
            ClockStateStore.DEFAULT_MORNING_DETECT_START_HOUR,
            ClockStateStore.DEFAULT_MORNING_DETECT_START_MINUTE,
            ClockStateStore.DEFAULT_MORNING_DETECT_END_HOUR,
            ClockStateStore.DEFAULT_MORNING_DETECT_END_MINUTE
        )
        assertEquals(7 * 60 + 29, mStart)
        assertEquals(7 * 60 + 58, mEnd)

        val (eStart, eEnd) = UsageStatsChecker.computeWindowMinutes(
            ClockStateStore.DEFAULT_EVENING_DETECT_START_HOUR,
            ClockStateStore.DEFAULT_EVENING_DETECT_START_MINUTE,
            ClockStateStore.DEFAULT_EVENING_DETECT_END_HOUR,
            ClockStateStore.DEFAULT_EVENING_DETECT_END_MINUTE
        )
        assertEquals(16 * 60 + 29, eStart)
        assertEquals(16 * 60 + 40, eEnd)

        // 边界防护：结束不晚于开始时自动顺延 1 分钟
        val (cStart, cEnd) = UsageStatsChecker.computeWindowMinutes(8, 0, 7, 30)
        assertEquals(8 * 60, cStart)
        assertEquals(8 * 60 + 1, cEnd)
    }

    @Test
    fun backupManager_jsonRoundTripPreservesCalendarsAlarmsHistoryAndGuardConfig() {
        val cal = Default2027Calendar.create()
        val overrides = cal.overrides.toMutableMap()
        overrides["2027-05-10"] = DayOverride(DayType.WORKDAY, "请年假测试", LeaveType.ANNUAL, 1.5f)
        val snap = BackupManager.BackupSnapshot(
            calendars = mapOf(2027 to cal.copy(overrides = overrides)),
            alarms = listOf(
                WorkAlarm(1, 7, 15, "早起", true, AlarmRepeatMode.WORKDAYS_ONLY, true, true, "content://ring/1", "清脆铃声")
            ),
            punchHistory = mapOf(
                "2027-05-10" to PunchHistoryStore.DailyPunch("07:52", "16:38")
            ),
            guardConfig = BackupManager.GuardConfigSnapshot(
                shiftStartHour = 8,
                shiftStartMinute = 30,
                eveningEnabled = true,
                guardFadeIn = false,
                guardRingtoneUri = "content://ring/2",
                guardRingtoneTitle = "柔和闹铃",
                detectionMode = ClockStateStore.MODE_USAGE_STATS,
                morningDetectStartHour = 7,
                morningDetectStartMinute = 20,
                morningDetectEndHour = 8,
                morningDetectEndMinute = 5,
                eveningDetectStartHour = 16,
                eveningDetectStartMinute = 25,
                eveningDetectEndHour = 16,
                eveningDetectEndMinute = 50
            )
        )
        val json = BackupManager.serializeSnapshot(snap)
        val restored = BackupManager.deserializeSnapshot(json)

        assertEquals(1, restored.calendars.size)
        assertEquals(LeaveType.ANNUAL, restored.calendars[2027]?.overrides?.get("2027-05-10")?.leaveType)
        assertEquals(1.5f, restored.calendars[2027]?.overrides?.get("2027-05-10")?.overtimeHours ?: 0f, 0.01f)
        assertEquals(1, restored.alarms.size)
        assertEquals("清脆铃声", restored.alarms[0].ringtoneTitle)
        assertEquals(true, restored.alarms[0].fadeIn)
        assertEquals("07:52", restored.punchHistory["2027-05-10"]?.morningTime)
        assertEquals("16:38", restored.punchHistory["2027-05-10"]?.eveningTime)
        assertEquals(false, restored.guardConfig.guardFadeIn)
        assertEquals("柔和闹铃", restored.guardConfig.guardRingtoneTitle)
        assertEquals(ClockStateStore.MODE_USAGE_STATS, restored.guardConfig.detectionMode)
        assertEquals(7, restored.guardConfig.morningDetectStartHour)
        assertEquals(20, restored.guardConfig.morningDetectStartMinute)
        assertEquals(8, restored.guardConfig.morningDetectEndHour)
        assertEquals(5, restored.guardConfig.morningDetectEndMinute)
        assertEquals(16, restored.guardConfig.eveningDetectStartHour)
        assertEquals(25, restored.guardConfig.eveningDetectStartMinute)
        assertEquals(16, restored.guardConfig.eveningDetectEndHour)
        assertEquals(50, restored.guardConfig.eveningDetectEndMinute)
    }

    @Test
    fun v22_default2026Calendar_andOffWorkPaydayAnnualLeaveOvertimeAnalytics() {
        // 1. 2026 默认节假日与调休历
        val cal2026 = Default2026Calendar.create()
        assertEquals(2026, cal2026.year)
        assertEquals(DayType.STATUTORY_HOLIDAY, CalendarRepository.resolveDayInfo(LocalDate.of(2026, 2, 17), cal2026).type)
        assertEquals(DayType.COMPENSATORY_WORK, CalendarRepository.resolveDayInfo(LocalDate.of(2026, 2, 14), cal2026).type)
        assertEquals(DayType.STATUTORY_HOLIDAY, CalendarRepository.resolveDayInfo(LocalDate.of(2026, 10, 1), cal2026).type)

        // 2. 下班倒计时与进度条
        val prog = WorkLifeAnalytics.computeOffWorkProgress(
            isWorkday = true,
            now = LocalTime.of(12, 15),
            shiftStart = LocalTime.of(8, 0),
            shiftEnd = LocalTime.of(16, 30)
        )
        assertTrue(prog.isDuringShift)
        assertEquals(50, prog.progressPercent)
        assertTrue(prog.statusText.contains("4 小时 15 分"))

        // 3. 发薪日遇休息日自动提前（2026-08-15 是周六 -> 提前至 2026-08-14 周五）
        val payday = WorkLifeAnalytics.computePaydayCountdown(
            today = LocalDate.of(2026, 8, 10),
            payDayOfMonth = 15,
            resolveDayInfo = { d -> CalendarRepository.resolveDayInfo(d, cal2026) }
        )
        assertTrue(payday.enabled)
        assertTrue(payday.adjustedFromRest)
        assertEquals(LocalDate.of(2026, 8, 14), payday.targetDate)
        assertEquals(4, payday.daysRemaining)
        assertTrue(payday.summaryText.contains("遇休提前至 08/14"))

        // 4. 年假余额追踪 + 平日/休息日/法定假三档加班费精准计算
        val overrides = cal2026.overrides.toMutableMap()
        overrides["2026-10-01"] = DayOverride(DayType.STATUTORY_HOLIDAY, "国庆加班", LeaveType.NONE, 4.0f) // 3x
        overrides["2026-10-17"] = DayOverride(DayType.REST_DAY, "周末加班", LeaveType.NONE, 5.0f)          // 2x
        overrides["2026-10-19"] = DayOverride(DayType.WORKDAY, "平日加班", LeaveType.NONE, 2.0f)           // 1.5x
        overrides["2026-10-20"] = DayOverride(DayType.WORKDAY, "休年假", LeaveType.ANNUAL, 0f)
        overrides["2026-10-21"] = DayOverride(DayType.WORKDAY, "正常出勤", LeaveType.NONE, 0f)
        val calMod = cal2026.copy(overrides = overrides)

        // 仅统计用户手动标记的年假（LeaveType.ANNUAL），不把推荐带薪假（PAID_LEAVE）误算为已休
        val bal = WorkLifeAnalytics.computeAnnualLeaveBalance(calMod, 5)
        assertEquals(1, bal.usedDays)
        assertEquals(4, bal.remainingDays)

        val cfg = WorkLifeAnalytics.OvertimePayConfig(
            monthlySalary = 0.0,
            directHourlyRate = 100.0,
            weekdayMultiplier = 1.5,
            restDayMultiplier = 2.0,
            statutoryMultiplier = 3.0
        )
        val ot = WorkLifeAnalytics.computeOvertimePay(YearMonth.of(2026, 10), calMod, cfg)
        assertEquals(2.0, ot.weekdayHours, 0.01)
        assertEquals(5.0, ot.restDayHours, 0.01)
        assertEquals(4.0, ot.statutoryHours, 0.01)
        // 2*1.5*100 + 5*2.0*100 + 4*3.0*100 = 300 + 1000 + 1200 = 2500
        assertEquals(2500.0, ot.estimatedPay, 0.01)
    }

    @Test
    fun v25_paidLeaveIsWorkday_manualLeaveSkips_andOvertimeDeferReqCodeIsIndependent() {
        val cal = Default2027Calendar.create()
        val paidDay = CalendarRepository.resolveDayInfo(LocalDate.of(2027, 8, 12), cal)
        val workAlarm = WorkAlarm(1, 7, 0, "起床", true, AlarmRepeatMode.WORKDAYS_ONLY)
        assertTrue(paidDay.isEffectiveWorkingDay)
        assertTrue(CalendarRepository.matchesAlarmDay(workAlarm, paidDay))
        assertTrue(WorkdayResolver.fromDayInfo(paidDay, cal).isWorkday)

        // 用户手动请年假覆盖后，才跳过闹钟与守护
        val overrides = cal.overrides.toMutableMap()
        overrides["2027-08-12"] = DayOverride(DayType.WORKDAY, "休年假", LeaveType.ANNUAL, 0f)
        val calWithLeave = cal.copy(overrides = overrides)
        val manualLeaveDay = CalendarRepository.resolveDayInfo(LocalDate.of(2027, 8, 12), calWithLeave)
        assertFalse(manualLeaveDay.isEffectiveWorkingDay)
        assertFalse(CalendarRepository.matchesAlarmDay(workAlarm, manualLeaveDay))
        assertFalse(WorkdayResolver.fromDayInfo(manualLeaveDay, calWithLeave).isWorkday)

        // 今天加班推后提醒请求码与贪睡独立
        assertTrue(GuardAlarmReceiver.REQ_OVERTIME_DEFER != 62003)
    }

    @Test
    fun v26_singleDayWorkdayAndRestOverride_andWidgetOpacityClamping() {
        val baseCal = Default2027Calendar.create()
        val workAlarm = WorkAlarm(1, 7, 0, "起床", true, AlarmRepeatMode.WORKDAYS_ONLY)

        // 1) 把普通工作日 2027-03-10（周三）单独改为放假（REST_DAY）
        val overrides = baseCal.overrides.toMutableMap()
        overrides["2027-03-10"] = DayOverride(DayType.REST_DAY, "手动设为放假")
        // 2) 把普通周六 2027-03-13 单独改为工作日（WORKDAY）
        overrides["2027-03-13"] = DayOverride(DayType.WORKDAY, "手动设为工作日")
        val customCal = baseCal.copy(overrides = overrides)

        val wedRest = CalendarRepository.resolveDayInfo(LocalDate.of(2027, 3, 10), customCal)
        assertEquals(DayType.REST_DAY, wedRest.type)
        assertFalse(wedRest.isEffectiveWorkingDay)
        assertFalse(CalendarRepository.matchesAlarmDay(workAlarm, wedRest))
        assertFalse(WorkdayResolver.fromDayInfo(wedRest, customCal).isWorkday)

        val satWork = CalendarRepository.resolveDayInfo(LocalDate.of(2027, 3, 13), customCal)
        assertEquals(DayType.WORKDAY, satWork.type)
        assertTrue(satWork.isEffectiveWorkingDay)
        assertTrue(CalendarRepository.matchesAlarmDay(workAlarm, satWork))
        assertTrue(WorkdayResolver.fromDayInfo(satWork, customCal).isWorkday)

        // 3) 小组件背景透明度钳制与 alpha 换算
        assertEquals(0, WidgetStylePrefs.clampOpacityPercent(-25))
        assertEquals(100, WidgetStylePrefs.clampOpacityPercent(150))
        assertEquals(0, WidgetStylePrefs.opacityPercentToAlpha(0))
        assertEquals(0, WidgetStylePrefs.borderAlphaForOpacity(0))
        assertEquals(217, WidgetStylePrefs.opacityPercentToAlpha(85))
        assertEquals(255, WidgetStylePrefs.opacityPercentToAlpha(100))
    }
}
