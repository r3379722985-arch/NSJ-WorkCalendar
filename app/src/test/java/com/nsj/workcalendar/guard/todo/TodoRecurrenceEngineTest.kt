package com.nsj.workcalendar.guard.todo

import com.nsj.workcalendar.guard.data.BackupManager
import com.nsj.workcalendar.guard.data.DayOverride
import com.nsj.workcalendar.guard.data.DayType
import com.nsj.workcalendar.guard.data.YearCalendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId

class TodoRecurrenceEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testZone: ZoneId = ZoneId.of("Asia/Shanghai")

    private fun epochMillis(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        LocalDateTime.of(year, month, day, hour, minute)
            .atZone(testZone)
            .toInstant()
            .toEpochMilli()

    /** 默认周一至周五工作日，支持自定义额外休假与调休补班 */
    private fun customWorkday(
        extraHolidays: Set<LocalDate> = emptySet(),
        compWorkdays: Set<LocalDate> = emptySet()
    ): (LocalDate) -> Boolean = { date ->
        when {
            date in compWorkdays -> true
            date in extraHolidays -> false
            else -> date.dayOfWeek != DayOfWeek.SATURDAY && date.dayOfWeek != DayOfWeek.SUNDAY
        }
    }

    private fun todo(
        id: String = "t-1",
        type: TodoItemType = TodoItemType.TIMED_TODO,
        title: String = "测试任务",
        content: String = "",
        startDate: LocalDate? = LocalDate.of(2026, 1, 5),
        rule: RecurrenceRule = RecurrenceRule.ONCE,
        intervalN: Int = 1,
        weeklyDays: Set<Int> = emptySet(),
        policy: NonWorkdayPolicy = NonWorkdayPolicy.AS_USUAL,
        dueHour: Int? = 9,
        dueMinute: Int? = 0,
        reminderLevel: ReminderLevel = ReminderLevel.NONE,
        reminderLeadTime: ReminderLeadTime = ReminderLeadTime.ON_TIME,
        completed: Boolean = false,
        completedDates: Set<String> = emptySet(),
        completedAtEpochMs: Long? = null,
        archived: Boolean = false
    ) = TodoMemoItem(
        id = id,
        type = type,
        title = title,
        content = content,
        startDateIso = startDate?.toString(),
        dueHour = dueHour,
        dueMinute = dueMinute,
        recurrenceRule = rule,
        intervalN = intervalN,
        weeklyDays = weeklyDays,
        nonWorkdayPolicy = policy,
        reminderLevel = reminderLevel,
        reminderLeadTime = reminderLeadTime,
        completed = completed,
        completedDates = completedDates,
        completedAtEpochMs = completedAtEpochMs,
        archived = archived
    )

    // ==================== 1. 全部 10 种循环规则测试 ====================

    @Test
    fun rule_once_and_daily_and_weekly() {
        val isWork = customWorkday()

        // 1) ONCE
        val onceItem = todo(startDate = LocalDate.of(2026, 3, 10), rule = RecurrenceRule.ONCE)
        assertTrue(TodoRecurrenceEngine.occursOn(onceItem, LocalDate.of(2026, 3, 10), isWork))
        assertFalse(TodoRecurrenceEngine.occursOn(onceItem, LocalDate.of(2026, 3, 11), isWork))

        // 2) DAILY
        val dailyItem = todo(startDate = LocalDate.of(2026, 3, 10), rule = RecurrenceRule.DAILY)
        assertFalse(TodoRecurrenceEngine.occursOn(dailyItem, LocalDate.of(2026, 3, 9), isWork))
        assertTrue(TodoRecurrenceEngine.occursOn(dailyItem, LocalDate.of(2026, 3, 10), isWork))
        assertTrue(TodoRecurrenceEngine.occursOn(dailyItem, LocalDate.of(2026, 3, 14), isWork))

        // 3) WEEKLY (默认取 startDate 星期 + 自定义多星期)
        val weeklyDefault = todo(startDate = LocalDate.of(2026, 3, 9), rule = RecurrenceRule.WEEKLY)
        assertTrue(TodoRecurrenceEngine.occursOn(weeklyDefault, LocalDate.of(2026, 3, 16), isWork))
        assertFalse(TodoRecurrenceEngine.occursOn(weeklyDefault, LocalDate.of(2026, 3, 17), isWork))

        val weeklyMulti = todo(
            startDate = LocalDate.of(2026, 3, 9),
            rule = RecurrenceRule.WEEKLY,
            weeklyDays = setOf(DayOfWeek.MONDAY.value, DayOfWeek.WEDNESDAY.value, DayOfWeek.FRIDAY.value)
        )
        assertTrue(TodoRecurrenceEngine.occursOn(weeklyMulti, LocalDate.of(2026, 3, 11), isWork))
        assertTrue(TodoRecurrenceEngine.occursOn(weeklyMulti, LocalDate.of(2026, 3, 13), isWork))
        assertFalse(TodoRecurrenceEngine.occursOn(weeklyMulti, LocalDate.of(2026, 3, 12), isWork))
    }

    @Test
    fun rule_monthly_leapYear_and_31stClamping() {
        val isWork = customWorkday()

        val monthly31 = todo(startDate = LocalDate.of(2024, 1, 31), rule = RecurrenceRule.MONTHLY)
        assertTrue(TodoRecurrenceEngine.occursOn(monthly31, LocalDate.of(2024, 1, 31), isWork))
        assertFalse(TodoRecurrenceEngine.occursOn(monthly31, LocalDate.of(2024, 2, 28), isWork))
        assertTrue(TodoRecurrenceEngine.occursOn(monthly31, LocalDate.of(2024, 2, 29), isWork))
        assertTrue(TodoRecurrenceEngine.occursOn(monthly31, LocalDate.of(2024, 4, 30), isWork))
        assertTrue(TodoRecurrenceEngine.occursOn(monthly31, LocalDate.of(2024, 5, 31), isWork))
        assertTrue(TodoRecurrenceEngine.occursOn(monthly31, LocalDate.of(2025, 2, 28), isWork))

        val leapStart = todo(startDate = LocalDate.of(2024, 2, 29), rule = RecurrenceRule.MONTHLY)
        assertTrue(TodoRecurrenceEngine.occursOn(leapStart, LocalDate.of(2025, 2, 28), isWork))
        assertTrue(TodoRecurrenceEngine.occursOn(leapStart, LocalDate.of(2028, 2, 29), isWork))
        assertFalse(TodoRecurrenceEngine.occursOn(leapStart, LocalDate.of(2028, 2, 28), isWork))
    }

    @Test
    fun rule_everyNDays_and_everyNWorkdays() {
        val isWork = customWorkday(
            extraHolidays = setOf(LocalDate.of(2026, 1, 7))
        )
        val every3Days = todo(
            startDate = LocalDate.of(2026, 1, 5),
            rule = RecurrenceRule.EVERY_N_DAYS,
            intervalN = 3
        )
        assertTrue(TodoRecurrenceEngine.occursOn(every3Days, LocalDate.of(2026, 1, 5), isWork))
        assertFalse(TodoRecurrenceEngine.occursOn(every3Days, LocalDate.of(2026, 1, 7), isWork))
        assertTrue(TodoRecurrenceEngine.occursOn(every3Days, LocalDate.of(2026, 1, 8), isWork))
        assertTrue(TodoRecurrenceEngine.occursOn(every3Days, LocalDate.of(2026, 1, 11), isWork))

        val every2Workdays = todo(
            startDate = LocalDate.of(2026, 1, 5),
            rule = RecurrenceRule.EVERY_N_WORKDAYS,
            intervalN = 2
        )
        assertTrue(TodoRecurrenceEngine.occursOn(every2Workdays, LocalDate.of(2026, 1, 5), isWork))
        assertFalse(TodoRecurrenceEngine.occursOn(every2Workdays, LocalDate.of(2026, 1, 6), isWork))
        assertFalse(TodoRecurrenceEngine.occursOn(every2Workdays, LocalDate.of(2026, 1, 7), isWork))
        assertTrue(TodoRecurrenceEngine.occursOn(every2Workdays, LocalDate.of(2026, 1, 8), isWork))
        assertFalse(TodoRecurrenceEngine.occursOn(every2Workdays, LocalDate.of(2026, 1, 9), isWork))
        assertTrue(TodoRecurrenceEngine.occursOn(every2Workdays, LocalDate.of(2026, 1, 12), isWork))
    }

    @Test
    fun rule_workdaysOnly_and_restdaysOnly() {
        val isWork = customWorkday(
            extraHolidays = setOf(LocalDate.of(2026, 5, 1)),
            compWorkdays = setOf(LocalDate.of(2026, 5, 9))
        )

        val workOnly = todo(startDate = LocalDate.of(2026, 5, 1), rule = RecurrenceRule.WORKDAYS_ONLY)
        assertFalse(TodoRecurrenceEngine.occursOn(workOnly, LocalDate.of(2026, 5, 1), isWork))
        assertTrue(TodoRecurrenceEngine.occursOn(workOnly, LocalDate.of(2026, 5, 4), isWork))
        assertTrue(TodoRecurrenceEngine.occursOn(workOnly, LocalDate.of(2026, 5, 9), isWork))

        val restOnly = todo(startDate = LocalDate.of(2026, 5, 1), rule = RecurrenceRule.RESTDAYS_ONLY)
        assertTrue(TodoRecurrenceEngine.occursOn(restOnly, LocalDate.of(2026, 5, 1), isWork))
        assertFalse(TodoRecurrenceEngine.occursOn(restOnly, LocalDate.of(2026, 5, 4), isWork))
        assertFalse(TodoRecurrenceEngine.occursOn(restOnly, LocalDate.of(2026, 5, 9), isWork))
        assertTrue(TodoRecurrenceEngine.occursOn(restOnly, LocalDate.of(2026, 5, 10), isWork))
    }

    @Test
    fun rule_monthlyNthWorkday_and_monthlyLastWorkday() {
        val isWork = customWorkday(extraHolidays = setOf(LocalDate.of(2026, 5, 1)))

        val nth3 = todo(
            startDate = LocalDate.of(2026, 5, 1),
            rule = RecurrenceRule.MONTHLY_NTH_WORKDAY,
            intervalN = 3
        )
        assertTrue(TodoRecurrenceEngine.occursOn(nth3, LocalDate.of(2026, 5, 6), isWork))
        assertFalse(TodoRecurrenceEngine.occursOn(nth3, LocalDate.of(2026, 5, 5), isWork))

        val nth30 = todo(
            startDate = LocalDate.of(2026, 5, 1),
            rule = RecurrenceRule.MONTHLY_NTH_WORKDAY,
            intervalN = 30
        )
        assertTrue(TodoRecurrenceEngine.occursOn(nth30, LocalDate.of(2026, 5, 29), isWork))

        val lastWork = todo(
            startDate = LocalDate.of(2026, 5, 1),
            rule = RecurrenceRule.MONTHLY_LAST_WORKDAY
        )
        assertTrue(TodoRecurrenceEngine.occursOn(lastWork, LocalDate.of(2026, 5, 29), isWork))
        assertFalse(TodoRecurrenceEngine.occursOn(lastWork, LocalDate.of(2026, 5, 31), isWork))
    }

    // ==================== 2. 非工作日策略、跨年与边界防死循环 ====================

    @Test
    fun nonWorkdayPolicies_allFour_withLongHoliday() {
        val longHoliday = (1..10).map { LocalDate.of(2026, 10, it) }.toSet()
        val isWork = customWorkday(
            extraHolidays = longHoliday,
            compWorkdays = setOf(LocalDate.of(2026, 10, 11))
        )
        val midHoliday = LocalDate.of(2026, 10, 5)

        val postpone = todo(startDate = midHoliday, policy = NonWorkdayPolicy.POSTPONE_NEXT_WORKDAY)
        assertFalse(TodoRecurrenceEngine.occursOn(postpone, midHoliday, isWork))
        assertTrue(TodoRecurrenceEngine.occursOn(postpone, LocalDate.of(2026, 10, 11), isWork))

        val advance = todo(startDate = midHoliday, policy = NonWorkdayPolicy.ADVANCE_PREV_WORKDAY)
        assertFalse(TodoRecurrenceEngine.occursOn(advance, midHoliday, isWork))
        assertTrue(TodoRecurrenceEngine.occursOn(advance, LocalDate.of(2026, 9, 30), isWork))

        val skip = todo(startDate = midHoliday, policy = NonWorkdayPolicy.SKIP)
        assertFalse(TodoRecurrenceEngine.occursOn(skip, midHoliday, isWork))
        assertNull(TodoRecurrenceEngine.resolveOnceEffectiveDate(skip, isWork))

        val asUsual = todo(startDate = midHoliday, policy = NonWorkdayPolicy.AS_USUAL)
        assertTrue(TodoRecurrenceEngine.occursOn(asUsual, midHoliday, isWork))
    }

    @Test
    fun crossYear_postpone_and_advance_forMonthlyAndOnce() {
        val isWork = customWorkday(
            extraHolidays = setOf(
                LocalDate.of(2026, 12, 31),
                LocalDate.of(2027, 1, 1)
            )
        )

        val monthly31Postpone = todo(
            startDate = LocalDate.of(2026, 1, 31),
            rule = RecurrenceRule.MONTHLY,
            policy = NonWorkdayPolicy.POSTPONE_NEXT_WORKDAY
        )
        assertFalse(TodoRecurrenceEngine.occursOn(monthly31Postpone, LocalDate.of(2026, 12, 31), isWork))
        assertTrue(TodoRecurrenceEngine.occursOn(monthly31Postpone, LocalDate.of(2027, 1, 4), isWork))

        val monthly1Advance = todo(
            startDate = LocalDate.of(2026, 1, 1),
            rule = RecurrenceRule.MONTHLY,
            policy = NonWorkdayPolicy.ADVANCE_PREV_WORKDAY
        )
        assertFalse(TodoRecurrenceEngine.occursOn(monthly1Advance, LocalDate.of(2027, 1, 1), isWork))
        assertTrue(TodoRecurrenceEngine.occursOn(monthly1Advance, LocalDate.of(2026, 12, 30), isWork))
    }

    @Test(timeout = 2000L)
    fun missingFutureYearAndAllFalseWorkday_neverInfiniteLoops() {
        val throwingProvider: (LocalDate) -> Boolean = { date ->
            if (date.year >= 2028) throw NoSuchElementException("缺少 ${date.year} 年数据")
            date.dayOfWeek != DayOfWeek.SATURDAY && date.dayOfWeek != DayOfWeek.SUNDAY
        }
        val item2028 = todo(
            startDate = LocalDate.of(2028, 1, 1),
            rule = RecurrenceRule.ONCE,
            policy = NonWorkdayPolicy.POSTPONE_NEXT_WORKDAY
        )
        assertEquals(LocalDate.of(2028, 1, 3), TodoRecurrenceEngine.resolveOnceEffectiveDate(item2028, throwingProvider))
        assertTrue(TodoRecurrenceEngine.occursOn(item2028, LocalDate.of(2028, 1, 3), throwingProvider))

        val alwaysRest: (LocalDate) -> Boolean = { false }
        val sat = LocalDate.of(2026, 5, 2)
        assertEquals(LocalDate.of(2026, 5, 4), TodoRecurrenceEngine.findNextWorkday(sat, alwaysRest))
        assertEquals(LocalDate.of(2026, 5, 1), TodoRecurrenceEngine.findPrevWorkday(sat, alwaysRest))

        val monthlyLast = todo(startDate = LocalDate.of(2026, 5, 1), rule = RecurrenceRule.MONTHLY_LAST_WORKDAY)
        assertTrue(TodoRecurrenceEngine.occursOn(monthlyLast, LocalDate.of(2026, 5, 29), alwaysRest))

        val monthlyPostpone = todo(
            startDate = LocalDate.of(2026, 5, 2),
            rule = RecurrenceRule.MONTHLY,
            policy = NonWorkdayPolicy.POSTPONE_NEXT_WORKDAY
        )
        assertTrue(TodoRecurrenceEngine.occursOn(monthlyPostpone, LocalDate.of(2026, 5, 4), alwaysRest))
    }

    @Test
    fun onceTodo_skipPolicy_boundaryAndFutureOccurrence() {
        val isWork = customWorkday()
        val sat = LocalDate.of(2026, 5, 2)
        val skippedOnce = todo(
            id = "skip-once",
            startDate = sat,
            rule = RecurrenceRule.ONCE,
            policy = NonWorkdayPolicy.SKIP,
            reminderLevel = ReminderLevel.STRONG_ALARM
        )
        assertTrue(TodoRecurrenceEngine.isSkippedOnceTodo(skippedOnce, isWork))
        assertNull(TodoRecurrenceEngine.resolveOnceEffectiveDate(skippedOnce, isWork))
        assertNull(TodoRecurrenceEngine.resolveAlarmTargetDate(skippedOnce, sat.minusDays(1), isWork))
        assertEquals(0, TodoRecurrenceEngine.overdueDaysOn(skippedOnce, sat.plusDays(3), isWork))
        assertNull(TodoSystemAlarmHelper.computeScheduleForItem(skippedOnce, isWork, sat.minusDays(1)))

        val farFutureDaily = todo(
            id = "future-daily",
            startDate = LocalDate.of(2028, 3, 1),
            rule = RecurrenceRule.DAILY
        )
        assertEquals(
            LocalDate.of(2028, 3, 1),
            TodoRecurrenceEngine.findNextOccurrence(farFutureDaily, LocalDate.of(2026, 5, 1), isWork)
        )
    }

    // ==================== 3. 逾期滚存、周期重置与系统闹钟换算 ====================

    @Test
    fun overdueRollover_and_recurringReset_withoutClearingOnce() {
        val isWork = customWorkday()
        val dueDate = LocalDate.of(2026, 6, 1)
        val today = LocalDate.of(2026, 6, 4)

        val uncompletedOnce = todo(id = "once-1", startDate = dueDate, rule = RecurrenceRule.ONCE, completed = false)
        val completedOnce = todo(id = "once-2", startDate = dueDate, rule = RecurrenceRule.ONCE, completed = true)
        val dailyRecurring = todo(
            id = "daily-1",
            startDate = dueDate,
            rule = RecurrenceRule.DAILY,
            completed = true,
            completedDates = setOf("2026-06-03")
        )

        assertEquals(3, TodoRecurrenceEngine.overdueDaysOn(uncompletedOnce, today, isWork))
        assertTrue(TodoRecurrenceEngine.shouldDisplayOn(uncompletedOnce, today, isWork, today))
        assertEquals(0, TodoRecurrenceEngine.overdueDaysOn(completedOnce, today, isWork))
        assertEquals(0, TodoRecurrenceEngine.overdueDaysOn(dailyRecurring, today, isWork))
        assertFalse(dailyRecurring.isCompletedOn(today))
        assertTrue(dailyRecurring.isCompletedOn(LocalDate.of(2026, 6, 3)))

        val (resetList, resetCount) = TodoRecurrenceEngine.resetRecurringForNewDay(
            listOf(uncompletedOnce, completedOnce, dailyRecurring),
            today
        )
        assertEquals(1, resetCount)
        assertTrue(resetList.first { it.id == "once-2" }.completed)
        assertFalse(resetList.first { it.id == "daily-1" }.completed)

        val monthDates = TodoRecurrenceEngine.computeTodoDatesInMonth(
            items = listOf(uncompletedOnce, completedOnce),
            yearMonth = YearMonth.of(2026, 6),
            isWorkday = isWork,
            today = today,
            onlyIncomplete = true,
            includeOverdueRolloverOnToday = true
        )
        assertTrue(LocalDate.of(2026, 6, 1) in monthDates)
        assertTrue(today in monthDates)
        assertFalse(LocalDate.of(2026, 6, 2) in monthDates)
    }

    @Test
    fun systemAlarmHelper_leadTimeConversions_includingCrossMidnightAndLeapYear() {
        val onTime = TodoSystemAlarmHelper.computeAlarmSchedule(
            dueDate = LocalDate.of(2026, 5, 10),
            dueHour = 8,
            dueMinute = 30,
            leadTime = ReminderLeadTime.ON_TIME,
            title = "晨会"
        )
        assertEquals(8, onTime.alarmHour)
        assertEquals(30, onTime.alarmMinute)
        assertFalse(onTime.crossedMidnight)
        assertEquals(0, onTime.dayShift)

        val crossYear = TodoSystemAlarmHelper.computeAlarmSchedule(
            dueDate = LocalDate.of(2026, 1, 1),
            dueHour = 0,
            dueMinute = 15,
            leadTime = ReminderLeadTime.BEFORE_30_MIN,
            title = "零点发版"
        )
        assertEquals(LocalDate.of(2025, 12, 31), crossYear.triggerDateTime.toLocalDate())
        assertEquals(23, crossYear.alarmHour)
        assertEquals(45, crossYear.alarmMinute)
        assertTrue(crossYear.crossedMidnight)
        assertEquals(-1, crossYear.dayShift)
        assertTrue(crossYear.userHint.contains("跨零点"))

        val leapPrevDay = TodoSystemAlarmHelper.computeAlarmSchedule(
            dueDate = LocalDate.of(2024, 3, 1),
            dueHour = 9,
            dueMinute = 0,
            leadTime = ReminderLeadTime.BEFORE_1_DAY,
            title = "月度结算"
        )
        assertEquals(LocalDate.of(2024, 2, 29), leapPrevDay.triggerDateTime.toLocalDate())
        assertEquals(9, leapPrevDay.alarmHour)
        assertEquals(0, leapPrevDay.alarmMinute)
        assertEquals(-1, leapPrevDay.dayShift)
    }

    // ==================== 4. Store CRUD、损坏文件隔离与备份兼容 ====================

    @Test
    fun store_crud_archive_search_and_corruptedJsonPreservesOriginalData() {
        val storeFile = tempFolder.newFile("todo_store_test.json")
        storeFile.delete()
        val store = TodoMemoStore.createForFile(storeFile)

        val now = 1_800_000_000_000L
        val oldCompletedAt = now - 35L * TodoMemoItem.MILLIS_PER_DAY

        val itemWork = store.upsert(
            todo(
                id = "w1",
                title = "提交 Q2 报销单",
                startDate = LocalDate.of(2026, 5, 10),
                rule = RecurrenceRule.ONCE
            ).copy(content = "附 PDF 发票", tag = TodoTag.WORK),
            nowEpochMs = now
        )
        val itemOldDone = store.upsert(
            todo(
                id = "old1",
                title = "历史已完成事项",
                startDate = LocalDate.of(2026, 3, 1),
                rule = RecurrenceRule.ONCE,
                completed = true,
                completedAtEpochMs = oldCompletedAt
            ),
            nowEpochMs = now
        )
        val itemRecurring = store.upsert(
            todo(
                id = "rec1",
                title = "每日喝水打卡",
                startDate = LocalDate.of(2026, 5, 1),
                rule = RecurrenceRule.DAILY
            ).copy(tag = TodoTag.LIFE),
            nowEpochMs = now
        )

        val toggledRec = store.toggleCompleted(itemRecurring.id, LocalDate.of(2026, 5, 10), now)
        assertNotNull(toggledRec)
        assertFalse(toggledRec!!.completed)
        assertTrue(toggledRec.isCompletedOn(LocalDate.of(2026, 5, 10)))
        assertFalse(toggledRec.isCompletedOn(LocalDate.of(2026, 5, 11)))

        val archivedCount = store.autoArchiveCompletedOlderThan(30L, now)
        assertEquals(1, archivedCount)
        assertTrue(store.getById(itemOldDone.id)!!.archived)
        assertFalse(store.getById(itemWork.id)!!.archived)
        assertFalse(store.getById(itemRecurring.id)!!.archived)

        assertEquals(2, store.search("   ").size)
        assertEquals(1, store.search("  q2 ").size)
        assertEquals(1, store.search("PDF").size)
        assertEquals(1, store.search("生活").size)

        val invalidPayloads = listOf(
            "",
            "{not valid json",
            """{"schemaVersion": 1}""",
            """{"schemaVersion": 1, "items": "not-an-array"}""",
            """{"schemaVersion": 1, "items": [{"id": "x1", "title": ""}]}""",
            """{"schemaVersion": 1, "items": [{"id": "x2", "title": "坏日期", "startDateIso": "2026-13-45"}]}""",
            """{"schemaVersion": 1, "items": [{"id": "x3", "title": "坏规则", "recurrenceRule": "UNKNOWN_RULE"}]}"""
        )
        for (badJson in invalidPayloads) {
            val res = store.importJson(badJson, replaceExisting = true)
            assertTrue("应拒绝损坏 JSON: $badJson", res is TodoMemoStore.ImportResult.Error)
            assertEquals("原数据绝不能被清空", 3, store.getAll(includeArchived = true).size)
        }

        val exported = store.exportJson(now)
        assertTrue(store.delete(itemWork.id))
        assertEquals(2, store.getAll(includeArchived = true).size)

        val importOk = store.importJson(exported, replaceExisting = true)
        assertTrue(importOk is TodoMemoStore.ImportResult.Success)
        assertEquals(3, store.getAll(includeArchived = true).size)
        assertNotNull(store.getById("w1"))
    }

    @Test
    fun store_corruptedLocalFile_quarantinesBackupAndNeverSilentlyOverwrites() {
        val storeFile = tempFolder.newFile("corrupt_store_test.json")
        storeFile.writeText("{ broken json payload !!!", Charsets.UTF_8)

        val store = TodoMemoStore.createForFile(storeFile)
        val loaded = store.getAll(includeArchived = true)
        assertTrue(loaded.isEmpty())
        assertTrue(store.isLastLoadCorrupted())

        val backupFile = store.getLastCorruptBackupFile()
        assertNotNull(backupFile)
        assertTrue(backupFile!!.exists())
        assertEquals("{ broken json payload !!!", backupFile.readText(Charsets.UTF_8))

        // 跨天同步遇到损坏空列表时不得覆盖原损坏文件
        val sync = store.syncForNewDay(LocalDate.of(2026, 6, 1))
        assertFalse(sync.changed)
        assertEquals("{ broken json payload !!!", storeFile.readText(Charsets.UTF_8))
    }

    @Test
    fun store_cachedWorkdayPredicate_and_effectiveActionDateConsistency() {
        val storeFile = tempFolder.newFile("cache_store_test.json")
        storeFile.delete()
        val store = TodoMemoStore.createForFile(storeFile)

        val cal2026 = YearCalendar(
            year = 2026,
            title = "2026测试日历",
            overrides = mapOf(
                "2026-05-01" to DayOverride(DayType.STATUTORY_HOLIDAY, "劳动节"),
                "2026-05-09" to DayOverride(DayType.COMPENSATORY_WORK, "补班")
            )
        )
        val isWorkday = store.getCachedWorkdayPredicate(mapOf(2026 to cal2026))
        assertFalse(isWorkday(LocalDate.of(2026, 5, 1)))
        assertTrue(isWorkday(LocalDate.of(2026, 5, 9)))

        val workOnly = store.upsert(
            todo(
                id = "work-only-1",
                startDate = LocalDate.of(2026, 5, 1),
                rule = RecurrenceRule.WORKDAYS_ONLY
            )
        )
        // 5/1 休假，5/2-3 周末 -> 有效操作日应顺延到 5/4
        val actionDate = store.resolveEffectiveActionDate(workOnly, LocalDate.of(2026, 5, 1), isWorkday)
        assertEquals(LocalDate.of(2026, 5, 4), actionDate)

        val toggled = store.toggleCompletedForEffectiveDate(workOnly.id, LocalDate.of(2026, 5, 1), isWorkday)
        assertNotNull(toggled)
        assertTrue(store.isEffectivelyCompleted(toggled!!, LocalDate.of(2026, 5, 1), isWorkday))
    }

    @Test
    fun backupManager_partialTodoBackup_preservesExistingCalendarAndGuardConfig() {
        val existing = BackupManager.BackupSnapshot(
            calendars = mapOf(2026 to YearCalendar(2026, "原日历", emptyMap())),
            alarms = emptyList(),
            punchHistory = emptyMap(),
            guardConfig = BackupManager.GuardConfigSnapshot(shiftStartHour = 9, payDayOfMonth = 20),
            todoMemos = listOf(todo(id = "old-todo", title = "旧待办"))
        )
        val partialJson = """
            {
              "schemaVersion": 3,
              "todo_memos": [
                {
                  "id": "new-todo",
                  "type": "TIMED_TODO",
                  "title": "新导入待办",
                  "startDateIso": "2026-06-15",
                  "recurrenceRule": "ONCE",
                  "nonWorkdayPolicy": "AS_USUAL",
                  "reminderLevel": "STRONG_ALARM",
                  "reminderLeadTime": "ON_TIME",
                  "dueHour": 10,
                  "dueMinute": 0
                }
              ]
            }
        """.trimIndent()
        val incoming = BackupManager.deserializeSnapshot(partialJson)
        assertFalse(incoming.hasCalendarsNode)
        assertFalse(incoming.hasGuardConfigNode)
        assertEquals(1, incoming.todoMemos?.size)

        val merged = BackupManager.mergeSnapshotForRestore(existing, incoming)
        assertEquals(9, merged.guardConfig.shiftStartHour)
        assertEquals(20, merged.guardConfig.payDayOfMonth)
        assertEquals(1, merged.calendars.size)
        assertEquals("new-todo", merged.todoMemos?.single()?.id)
    }

    // ==================== 5. V3 待办应用内全屏闹钟计划器（TodoAlarmPlanner）严格单测 ====================

    @Test
    fun alarmPlanner_onceTodo_schedulesUncompleted_cancelsOnComplete_reschedulesOnUncomplete() {
        val isWork = customWorkday()
        val nowBeforeDue = epochMillis(2026, 6, 10, 8, 0)
        val nowAfterDue = epochMillis(2026, 6, 10, 9, 5)
        val expectedTrigger = epochMillis(2026, 6, 10, 9, 0)

        // 1) 未完成：正确生成精确触发计划
        val activeOnce = todo(
            id = "once-alarm-1",
            title = "提交季度复盘报告",
            content = "发给部门群",
            startDate = LocalDate.of(2026, 6, 10),
            rule = RecurrenceRule.ONCE,
            dueHour = 9,
            dueMinute = 0,
            reminderLevel = ReminderLevel.STRONG_ALARM,
            reminderLeadTime = ReminderLeadTime.ON_TIME,
            completed = false
        )
        val plannedBefore = TodoAlarmPlanner.planAll(
            items = listOf(activeOnce),
            nowMillis = nowBeforeDue,
            zoneId = testZone,
            isWorkday = isWork
        )
        assertEquals(1, plannedBefore.size)
        assertEquals("once-alarm-1", plannedBefore[0].todoId)
        assertEquals("2026-06-10", plannedBefore[0].occurrenceDateIso)
        assertEquals(expectedTrigger, plannedBefore[0].triggerAtMillis)
        assertEquals(0L, plannedBefore[0].leadTimeMinutes)
        assertTrue(plannedBefore[0].detail.contains("发给部门群"))
        assertTrue(TodoAlarmPlanner.isAlarmStillValidForTrigger(activeOnce, "2026-06-10"))

        // 2) 划掉（completed = true）：计划立即为空，二次防线也返回 false（闹钟彻底取消）
        val completedOnce = activeOnce.copy(completed = true)
        val plannedAfterComplete = TodoAlarmPlanner.planAll(
            items = listOf(completedOnce),
            nowMillis = nowBeforeDue,
            zoneId = testZone,
            isWorkday = isWork
        )
        assertTrue("划掉一次性待办后不得再生成闹钟计划", plannedAfterComplete.isEmpty())
        assertFalse(TodoAlarmPlanner.isAlarmStillValidForTrigger(completedOnce, "2026-06-10"))

        // 3) 取消勾选且仍在触发时间之前：重新生成精确触发计划
        val uncheckedOnce = completedOnce.copy(completed = false)
        val plannedAfterUncheck = TodoAlarmPlanner.planAll(
            items = listOf(uncheckedOnce),
            nowMillis = nowBeforeDue,
            zoneId = testZone,
            isWorkday = isWork
        )
        assertEquals(1, plannedAfterUncheck.size)
        assertEquals(expectedTrigger, plannedAfterUncheck[0].triggerAtMillis)

        // 4) 取消勾选但触发时间已过：不生成过去时间的误触发计划
        val plannedWhenPast = TodoAlarmPlanner.planAll(
            items = listOf(uncheckedOnce),
            nowMillis = nowAfterDue,
            zoneId = testZone,
            isWorkday = isWork
        )
        assertTrue(plannedWhenPast.isEmpty())
    }

    @Test
    fun alarmPlanner_recurringTodo_skipsCompletedDates_includingLeadTimes30MinAnd1Day() {
        val isWork = customWorkday()
        val now = epochMillis(2026, 6, 1, 8, 0) // 2026-06-01 周一 08:00

        // 场景 A：每天 09:00 + 提前 30 分钟（08:30 响铃）
        val dailyLead30 = todo(
            id = "rec-lead30",
            title = "站会准备",
            startDate = LocalDate.of(2026, 6, 1),
            rule = RecurrenceRule.DAILY,
            dueHour = 9,
            dueMinute = 0,
            reminderLevel = ReminderLevel.STRONG_ALARM,
            reminderLeadTime = ReminderLeadTime.BEFORE_30_MIN
        )
        val planToday = TodoAlarmPlanner.planNextForItem(dailyLead30, now, testZone, isWork)
        assertNotNull(planToday)
        assertEquals("2026-06-01", planToday!!.occurrenceDateIso)
        assertEquals(epochMillis(2026, 6, 1, 8, 30), planToday.triggerAtMillis)
        assertEquals(30L, planToday.leadTimeMinutes)

        // 划掉今天（2026-06-01）后，今天 08:30 的闹钟必须取消，自动跳到明天 2026-06-02 08:30
        val dailyLead30DoneToday = dailyLead30.copy(completedDates = setOf("2026-06-01"))
        val planTomorrow = TodoAlarmPlanner.planNextForItem(dailyLead30DoneToday, now, testZone, isWork)
        assertNotNull(planTomorrow)
        assertEquals("2026-06-02", planTomorrow!!.occurrenceDateIso)
        assertEquals(epochMillis(2026, 6, 2, 8, 30), planTomorrow.triggerAtMillis)
        assertFalse(TodoAlarmPlanner.isAlarmStillValidForTrigger(dailyLead30DoneToday, "2026-06-01"))
        assertTrue(TodoAlarmPlanner.isAlarmStillValidForTrigger(dailyLead30DoneToday, "2026-06-02"))

        // 场景 B：每天 09:00 + 提前 1 天（6/2 的任务在 6/1 09:00 响铃）
        val dailyLead1Day = todo(
            id = "rec-lead1d",
            title = "次日值班提醒",
            startDate = LocalDate.of(2026, 6, 1),
            rule = RecurrenceRule.DAILY,
            dueHour = 9,
            dueMinute = 0,
            reminderLevel = ReminderLevel.STRONG_ALARM,
            reminderLeadTime = ReminderLeadTime.BEFORE_1_DAY
        )
        val planForJune2 = TodoAlarmPlanner.planNextForItem(dailyLead1Day, now, testZone, isWork)
        assertNotNull(planForJune2)
        assertEquals("2026-06-02", planForJune2!!.occurrenceDateIso)
        assertEquals(epochMillis(2026, 6, 1, 9, 0), planForJune2.triggerAtMillis)
        assertEquals(1440L, planForJune2.leadTimeMinutes)

        // 提前划掉 6/2 这次后，必须跳过 6/1 09:00 这次提前提醒，改为排 6/3（触发于 6/2 09:00）
        val dailyLead1DayDoneJune2 = dailyLead1Day.copy(completedDates = setOf("2026-06-02"))
        val planForJune3 = TodoAlarmPlanner.planNextForItem(dailyLead1DayDoneJune2, now, testZone, isWork)
        assertNotNull(planForJune3)
        assertEquals("2026-06-03", planForJune3!!.occurrenceDateIso)
        assertEquals(epochMillis(2026, 6, 2, 9, 0), planForJune3.triggerAtMillis)

        // 场景 C：仅工作日任务在周五 08:00 被划掉 -> 自动跳过周末排到下周一 2026-06-08
        val fridayNow = epochMillis(2026, 6, 5, 8, 0)
        val workdaysTodo = todo(
            id = "rec-workdays",
            title = "晨间巡检",
            startDate = LocalDate.of(2026, 6, 1),
            rule = RecurrenceRule.WORKDAYS_ONLY,
            dueHour = 9,
            dueMinute = 0,
            reminderLevel = ReminderLevel.STRONG_ALARM,
            completedDates = setOf("2026-06-05")
        )
        val nextWorkdayPlan = TodoAlarmPlanner.planNextForItem(workdaysTodo, fridayNow, testZone, isWork)
        assertNotNull(nextWorkdayPlan)
        assertEquals("2026-06-08", nextWorkdayPlan!!.occurrenceDateIso)
        assertEquals(epochMillis(2026, 6, 8, 9, 0), nextWorkdayPlan.triggerAtMillis)

        // 场景 D：excludeTriggeredOccurrence 防止闹钟略微提前触发导致同一次发生重复排入
        val planExcludingJustFired = TodoAlarmPlanner.planAll(
            items = listOf(dailyLead30),
            nowMillis = epochMillis(2026, 6, 1, 8, 29),
            zoneId = testZone,
            isWorkday = isWork,
            excludeTriggeredOccurrence = "rec-lead30" to "2026-06-01"
        )
        assertEquals(1, planExcludingJustFired.size)
        assertEquals("2026-06-02", planExcludingJustFired[0].occurrenceDateIso)
    }

    @Test
    fun alarmPlanner_deletedArchivedNonStrongAndPinnedNote_areCompletelyExcluded() {
        val isWork = customWorkday()
        val now = epochMillis(2026, 6, 1, 8, 0)

        val archivedTodo = todo(
            id = "archived-1",
            startDate = LocalDate.of(2026, 6, 10),
            dueHour = 10,
            dueMinute = 0,
            reminderLevel = ReminderLevel.STRONG_ALARM,
            archived = true
        )
        val noneReminderTodo = todo(
            id = "none-1",
            startDate = LocalDate.of(2026, 6, 10),
            dueHour = 10,
            dueMinute = 0,
            reminderLevel = ReminderLevel.NONE
        )
        val normalReminderTodo = todo(
            id = "normal-1",
            startDate = LocalDate.of(2026, 6, 10),
            dueHour = 10,
            dueMinute = 0,
            reminderLevel = ReminderLevel.NORMAL
        )
        val pinnedNote = todo(
            id = "note-1",
            type = TodoItemType.PINNED_NOTE,
            startDate = null,
            dueHour = null,
            dueMinute = null,
            reminderLevel = ReminderLevel.STRONG_ALARM
        ).normalized()
        val noTimeTodo = todo(
            id = "notime-1",
            startDate = LocalDate.of(2026, 6, 10),
            dueHour = null,
            dueMinute = null,
            reminderLevel = ReminderLevel.STRONG_ALARM
        )

        val allExcluded = listOf(archivedTodo, noneReminderTodo, normalReminderTodo, pinnedNote, noTimeTodo)
        assertTrue(TodoAlarmPlanner.planAll(allExcluded, now, testZone, isWork).isEmpty())

        // 删除后列表为空
        assertTrue(TodoAlarmPlanner.planAll(emptyList(), now, testZone, isWork).isEmpty())

        // 二次防线对上述全部场景与已删除(null)均严格返回 false
        assertFalse(TodoAlarmPlanner.isAlarmStillValidForTrigger(null, "2026-06-10"))
        assertFalse(TodoAlarmPlanner.isAlarmStillValidForTrigger(archivedTodo, "2026-06-10"))
        assertFalse(TodoAlarmPlanner.isAlarmStillValidForTrigger(noneReminderTodo, "2026-06-10"))
        assertFalse(TodoAlarmPlanner.isAlarmStillValidForTrigger(normalReminderTodo, "2026-06-10"))
        assertFalse(TodoAlarmPlanner.isAlarmStillValidForTrigger(pinnedNote, "2026-06-10"))
        assertFalse(TodoAlarmPlanner.isAlarmStillValidForTrigger(noTimeTodo, "2026-06-10"))
    }

    @Test
    fun alarmPlanner_updatingTimeOrLeadTime_updatesTriggerTimestampPrecisely() {
        val isWork = customWorkday()
        val now = epochMillis(2026, 6, 1, 7, 0)

        val base = todo(
            id = "edit-time-1",
            title = "合同评审",
            startDate = LocalDate.of(2026, 6, 10),
            rule = RecurrenceRule.ONCE,
            dueHour = 9,
            dueMinute = 0,
            reminderLevel = ReminderLevel.STRONG_ALARM,
            reminderLeadTime = ReminderLeadTime.ON_TIME
        )
        val planInitial = TodoAlarmPlanner.planNextForItem(base, now, testZone, isWork)!!
        assertEquals(epochMillis(2026, 6, 10, 9, 0), planInitial.triggerAtMillis)

        // 修改提醒时间为 14:30
        val editedTime = base.copy(dueHour = 14, dueMinute = 30)
        val planEditedTime = TodoAlarmPlanner.planNextForItem(editedTime, now, testZone, isWork)!!
        assertEquals(epochMillis(2026, 6, 10, 14, 30), planEditedTime.triggerAtMillis)

        // 修改预提醒偏移为提前 30 分钟
        val editedLead30 = editedTime.copy(reminderLeadTime = ReminderLeadTime.BEFORE_30_MIN)
        val planLead30 = TodoAlarmPlanner.planNextForItem(editedLead30, now, testZone, isWork)!!
        assertEquals(epochMillis(2026, 6, 10, 14, 0), planLead30.triggerAtMillis)
        assertEquals(30L, planLead30.leadTimeMinutes)

        // 修改预提醒偏移为提前 1 天
        val editedLead1d = editedTime.copy(reminderLeadTime = ReminderLeadTime.BEFORE_1_DAY)
        val planLead1d = TodoAlarmPlanner.planNextForItem(editedLead1d, now, testZone, isWork)!!
        assertEquals(epochMillis(2026, 6, 9, 14, 30), planLead1d.triggerAtMillis)
        assertEquals(1440L, planLead1d.leadTimeMinutes)

        // 跨零点（00:15 提前 30 分钟 -> 前一天 23:45）与闰年提前 1 天（2024-03-01 -> 2024-02-29）
        val midnightCross = todo(
            id = "cross-midnight",
            startDate = LocalDate.of(2026, 6, 10),
            dueHour = 0,
            dueMinute = 15,
            reminderLevel = ReminderLevel.STRONG_ALARM,
            reminderLeadTime = ReminderLeadTime.BEFORE_30_MIN
        )
        val planCross = TodoAlarmPlanner.planNextForItem(midnightCross, now, testZone, isWork)!!
        assertEquals(epochMillis(2026, 6, 9, 23, 45), planCross.triggerAtMillis)

        val leapYearLead1d = todo(
            id = "leap-lead",
            startDate = LocalDate.of(2024, 3, 1),
            dueHour = 9,
            dueMinute = 0,
            reminderLevel = ReminderLevel.STRONG_ALARM,
            reminderLeadTime = ReminderLeadTime.BEFORE_1_DAY
        )
        val planLeap = TodoAlarmPlanner.planNextForItem(
            item = leapYearLead1d,
            nowMillis = epochMillis(2024, 2, 28, 8, 0),
            zoneId = testZone,
            isWorkday = isWork
        )!!
        assertEquals(epochMillis(2024, 2, 29, 9, 0), planLeap.triggerAtMillis)
    }

    @Test
    fun alarmScheduler_requestCodes_stayStrictlyInsideIsolatedRange() {
        val sampleIds = listOf(
            "todo-1",
            "todo-2",
            "polygenelubricants", // hashCode == Int.MIN_VALUE 边界
            "a1b2c3d4-e5f6-7890-abcd-ef1234567890"
        )
        for (id in sampleIds) {
            val mainCode = TodoAlarmScheduler.computeRequestCode(id)
            val snoozeCode = TodoAlarmScheduler.computeSnoozeRequestCode(id)
            assertTrue("主请求码应落在 700000..749999，实际=$mainCode", mainCode in 700_000..749_999)
            assertTrue("贪睡请求码应落在 750000..779999，实际=$snoozeCode", snoozeCode in 750_000..779_999)
            assertEquals(mainCode, TodoAlarmScheduler.computeRequestCode(id))
        }
    }
}
