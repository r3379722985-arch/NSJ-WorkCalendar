package com.nsj.workcalendar.guard.todo

import com.nsj.workcalendar.guard.data.CalendarRepository
import com.nsj.workcalendar.guard.data.YearCalendar
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.util.concurrent.ConcurrentHashMap

/**

纯函数式循环待办与工作日历计算引擎。

特性：

完整覆盖 10 种循环规则与 4 种非工作日策略；

接收 isWorkday: (LocalDate) -> Boolean，直接复用本地 CalendarRepository 工作日历，并提供快照内存缓存；

严格处理大小月/闰年 31 日钳位、跨月/跨年顺延与提前、连续长假、一次性待办 + SKIP 跳过边界；

缺失未来年份数据或极端全休数据时设置 366 天最大步数上限并安全回退周一至周五，绝不死循环。
*/
object TodoRecurrenceEngine {

/** 跨长假/缺失年份搜索最大步数上限（防死循环） */
const val MAX_SEARCH_STEPS = 366

/** EVERY_N_WORKDAYS 精确逐日计数的最大跨度上限（20 年），超长跨度自动回退周末数学估算 */
private const val MAX_EXACT_WORKDAY_SPAN_DAYS = 366L * 20L

/**

展示在某一天列表中的待办投影（区分当日计划与历史逾期滚存）。
*/
data class DailyTodoEntry(
val item: TodoMemoItem,
val displayDate: LocalDate,
val isCompleted: Boolean,
val overdueDays: Int,
val isRolledOver: Boolean
)

/**

基于 CalendarRepository 构建带快照与单次渲染缓存的工作日判定函数：

仅读取一次 getAllCalendars()，避免月历 42 格与多条目循环计算反复读盘与比对大 JSON。
*/
fun workdayPredicate(repo: CalendarRepository): (LocalDate) -> Boolean =
workdayPredicate(repo.getAllCalendars())

/**

基于内存年份日历表构建带缓存的工作日判定函数（缺失年份自动回退周一至周五）。
*/
fun workdayPredicate(calendars: Map<Int, YearCalendar>): (LocalDate) -> Boolean {
val cache = ConcurrentHashMap<LocalDate, Boolean>()
return { date ->
cache.getOrPut(date) {
val yearCal = calendars[date.year]
if (yearCal != null) {
CalendarRepository.resolveDayInfo(date, yearCal).isEffectiveWorkingDay
} else {
isDefaultWeekday(date)
}
}
}
}

/**

默认周末回退判定：周一至周五为工作日，周六日为休息日。
*/
fun isDefaultWeekday(date: LocalDate): Boolean =
date.dayOfWeek != DayOfWeek.SATURDAY && date.dayOfWeek != DayOfWeek.SUNDAY

/**

安全调用外部 isWorkday：若外部因缺失年份抛出异常，自动回退周一至周五判定。
*/
fun safeIsWorkday(date: LocalDate, isWorkday: (LocalDate) -> Boolean): Boolean =
try {
isWorkday(date)
} catch (_: Throwable) {
isDefaultWeekday(date)
}

/**

查找严格晚于 [fromDate] 的下一个工作日。

最多向后搜索 [MAX_SEARCH_STEPS] 天；若仍未找到（如缺失年份/全休异常数据），回退至周末规则判定，绝不死循环。
*/
fun findNextWorkday(
fromDate: LocalDate,
isWorkday: (LocalDate) -> Boolean
): LocalDate {
for (step in 1..MAX_SEARCH_STEPS) {
val candidate = fromDate.plusDays(step.toLong())
if (safeIsWorkday(candidate, isWorkday)) {
return candidate
}
}
for (step in 1..7) {
val candidate = fromDate.plusDays(step.toLong())
if (isDefaultWeekday(candidate)) {
return candidate
}
}
return fromDate.plusDays(1)
}

/**

查找严格早于 [fromDate] 的上一个工作日。

最多向前搜索 [MAX_SEARCH_STEPS] 天；若仍未找到，回退至周末规则判定，绝不死循环。
*/
fun findPrevWorkday(
fromDate: LocalDate,
isWorkday: (LocalDate) -> Boolean
): LocalDate {
for (step in 1..MAX_SEARCH_STEPS) {
val candidate = fromDate.minusDays(step.toLong())
if (safeIsWorkday(candidate, isWorkday)) {
return candidate
}
}
for (step in 1..7) {
val candidate = fromDate.minusDays(step.toLong())
if (isDefaultWeekday(candidate)) {
return candidate
}
}
return fromDate.minusDays(1)
}

/**

按非工作日策略将名义日期 [nominalDate] 换算为实际执行日期（SKIP 在非工作日返回 null）。
*/
fun adjustNominalDate(
nominalDate: LocalDate,
policy: NonWorkdayPolicy,
isWorkday: (LocalDate) -> Boolean
): LocalDate? {
if (policy == NonWorkdayPolicy.AS_USUAL) return nominalDate
if (safeIsWorkday(nominalDate, isWorkday)) return nominalDate
return when (policy) {
NonWorkdayPolicy.AS_USUAL -> nominalDate
NonWorkdayPolicy.SKIP -> null
NonWorkdayPolicy.POSTPONE_NEXT_WORKDAY -> findNextWorkday(nominalDate, isWorkday)
NonWorkdayPolicy.ADVANCE_PREV_WORKDAY -> findPrevWorkday(nominalDate, isWorkday)
}
}

/**

计算一次性待办（ONCE）经过非工作日策略调整后的实际到期日。

若策略为 SKIP 且起始日落在非工作日，严格返回 null（绝不回退原非工作日）。
*/
fun resolveOnceEffectiveDate(
item: TodoMemoItem,
isWorkday: (LocalDate) -> Boolean
): LocalDate? {
if (item.type != TodoItemType.TIMED_TODO || item.recurrenceRule != RecurrenceRule.ONCE) {
return null
}
val startDate = item.startDateOrNull() ?: return null
return adjustNominalDate(startDate, item.nonWorkdayPolicy, isWorkday)
}

/**

判断一次性待办是否因「非工作日跳过（SKIP）」策略而被跳过。
*/
fun isSkippedOnceTodo(
item: TodoMemoItem,
isWorkday: (LocalDate) -> Boolean
): Boolean {
if (item.type != TodoItemType.TIMED_TODO || item.recurrenceRule != RecurrenceRule.ONCE) {
return false
}
val startDate = item.startDateOrNull() ?: return false
return item.nonWorkdayPolicy == NonWorkdayPolicy.SKIP && !safeIsWorkday(startDate, isWorkday)
}

/**

计算提醒/系统闹钟应绑定的目标日期：

一次性待办 + SKIP 且落在非工作日时，严格返回 null（不误设闹钟）；

周期性任务从 [referenceDate] 起推算下一次真实发生日（受 366 天上限保护）。
*/
fun resolveAlarmTargetDate(
item: TodoMemoItem,
referenceDate: LocalDate,
isWorkday: (LocalDate) -> Boolean
): LocalDate? {
if (item.archived || item.type != TodoItemType.TIMED_TODO) return null
if (item.recurrenceRule == RecurrenceRule.ONCE) {
return resolveOnceEffectiveDate(item, isWorkday)
}
return findNextOccurrence(item, referenceDate, isWorkday)
}

/**

计算指定月份的第 N 个工作日（1-based；若 N 超过当月总工作日，钳位到当月最后一个工作日）。

若整月均无工作日，仅在连续 MAX_SEARCH_STEPS 天均无工作日（数据缺失/全休异常）时回退周末规则。
*/
fun resolveMonthlyNthWorkday(
ym: YearMonth,
nth: Int,
isWorkday: (LocalDate) -> Boolean
): LocalDate? {
val targetIndex = nth.coerceAtLeast(1)
val workdays = ArrayList<LocalDate>(24)
for (d in 1..ym.lengthOfMonth()) {
val date = ym.atDay(d)
if (safeIsWorkday(date, isWorkday)) {
workdays.add(date)
}
}
if (workdays.isNotEmpty()) {
return workdays[(targetIndex - 1).coerceAtMost(workdays.lastIndex)]
}
if (!hasAnyWorkdayWithinLimit(ym.atDay(1), isWorkday)) {
val fallback = (1..ym.lengthOfMonth())
.map { ym.atDay(it) }
.filter { isDefaultWeekday(it) }
if (fallback.isNotEmpty()) {
return fallback[(targetIndex - 1).coerceAtMost(fallback.lastIndex)]
}
}
return null
}

/**

计算指定月份的最后一个工作日。
*/
fun resolveMonthlyLastWorkday(
ym: YearMonth,
isWorkday: (LocalDate) -> Boolean
): LocalDate? {
for (d in ym.lengthOfMonth() downTo 1) {
val date = ym.atDay(d)
if (safeIsWorkday(date, isWorkday)) {
return date
}
}
if (!hasAnyWorkdayWithinLimit(ym.atDay(1), isWorkday)) {
for (d in ym.lengthOfMonth() downTo 1) {
val date = ym.atDay(d)
if (isDefaultWeekday(date)) return date
}
}
return null
}

/**

核心判定：该条目在 [targetDate] 是否有计划日程发生（不含逾期滚存与归档过滤）。
*/
fun occursOn(
item: TodoMemoItem,
targetDate: LocalDate,
isWorkday: (LocalDate) -> Boolean
): Boolean {
if (item.type != TodoItemType.TIMED_TODO) return false
val startDate = item.startDateOrNull() ?: return false

return when (item.recurrenceRule) {
RecurrenceRule.ONCE -> {
resolveOnceEffectiveDate(item, isWorkday) == targetDate
}

 RecurrenceRule.WORKDAYS_ONLY -> {
     if (targetDate.isBefore(startDate)) return false
     if (safeIsWorkday(targetDate, isWorkday)) {
         true
     } else {
         isDefaultWeekday(targetDate) && !hasAnyWorkdayWithinLimit(targetDate, isWorkday)
     }
 }

 RecurrenceRule.RESTDAYS_ONLY -> {
     !targetDate.isBefore(startDate) && !safeIsWorkday(targetDate, isWorkday)
 }

 RecurrenceRule.EVERY_N_WORKDAYS -> {
     matchesEveryNWorkdays(startDate, item.intervalN, targetDate, isWorkday)
 }

 RecurrenceRule.MONTHLY_NTH_WORKDAY -> {
     if (targetDate.isBefore(startDate)) return false
     val resolved = resolveMonthlyNthWorkday(YearMonth.from(targetDate), item.intervalN, isWorkday)
     resolved == targetDate && !resolved.isBefore(startDate)
 }

 RecurrenceRule.MONTHLY_LAST_WORKDAY -> {
     if (targetDate.isBefore(startDate)) return false
     val resolved = resolveMonthlyLastWorkday(YearMonth.from(targetDate), isWorkday)
     resolved == targetDate && !resolved.isBefore(startDate)
 }

 RecurrenceRule.DAILY,
 RecurrenceRule.WEEKLY,
 RecurrenceRule.MONTHLY,
 RecurrenceRule.EVERY_N_DAYS -> {
     matchesCalendarRuleWithPolicy(item, startDate, targetDate, isWorkday)
 }


}
}

/**

某日是否应展示该条目（综合了当日计划发生与一次性未完成待办的次日自动滚存）。

归档条目与无日期置顶便签返回 false（置顶便签在独立便签区展示）；

一次性待办 + SKIP 落在非工作日时，resolveOnceEffectiveDate 为 null，不展示也不计逾期；

一次性待办未完成且已逾期时，在 [today] 自动滚存展示；

周期性任务仅在其发生日展示，跨天不累计逾期、不滚存。
*/
fun shouldDisplayOn(
item: TodoMemoItem,
queryDate: LocalDate,
isWorkday: (LocalDate) -> Boolean,
today: LocalDate = LocalDate.now()
): Boolean {
if (item.archived || item.type != TodoItemType.TIMED_TODO) return false
if (occursOn(item, queryDate, isWorkday)) return true
if (!item.isRecurring && !item.completed && queryDate == today) {
return overdueDaysOn(item, today, isWorkday) > 0
}
return false
}

/**

计算准确逾期天数：

仅针对未归档、未完成的一次性定时待办（ONCE）；

基于非工作日策略调整后的实际到期日与 [referenceDate] 差值计算（SKIP 跳过则返回 0）；

周期性任务、置顶便签、已完成/已归档任务一律返回 0（绝不重复累计逾期）。
*/
fun overdueDaysOn(
item: TodoMemoItem,
referenceDate: LocalDate,
isWorkday: (LocalDate) -> Boolean
): Int {
if (item.archived || item.type != TodoItemType.TIMED_TODO) return 0
if (item.isRecurring || item.completed) return 0
val effectiveDueDate = resolveOnceEffectiveDate(item, isWorkday) ?: return 0
val diff = ChronoUnit.DAYS.between(effectiveDueDate, referenceDate)
return if (diff > 0L) diff.toInt() else 0
}

/**

跨天自动重置周期性任务状态：

周期性任务使用 completedDates 按日追踪，若其布尔 completed 误为 true 则重置为 false；

绝对不误清空一次性待办（ONCE）与置顶便签（PINNED_NOTE）的已完成状态。
*/
fun resetRecurringForNewDay(
items: List<TodoMemoItem>,
today: LocalDate
): Pair<List<TodoMemoItem>, Int> {
var resetCount = 0
val updated = items.map { item ->
if (item.isRecurring && item.completed) {
resetCount++
item.copy(completed = false)
} else {
item
}
}
return updated to resetCount
}

/**

查找从 [fromDate]（含）起的下一次计划发生日期（受 MAX_SEARCH_STEPS = 366 保护，绝不死循环）：

一次性待办严格按 resolveOnceEffectiveDate 返回（SKIP 落在非工作日时返回 null）；

起始日远在未来的周期性任务会安全跳至合理起点后在 366 天窗口内检索，避免超过 1 年的未来计划误判为 null。
*/
fun findNextOccurrence(
item: TodoMemoItem,
fromDate: LocalDate,
isWorkday: (LocalDate) -> Boolean
): LocalDate? {
if (item.archived || item.type != TodoItemType.TIMED_TODO) return null
if (item.recurrenceRule == RecurrenceRule.ONCE) {
return resolveOnceEffectiveDate(item, isWorkday)
}
val startDate = item.startDateOrNull() ?: return null
val searchStart = if (fromDate.isBefore(startDate)) {
if (item.recurrenceRule.supportsNonWorkdayPolicy &&
item.nonWorkdayPolicy == NonWorkdayPolicy.ADVANCE_PREV_WORKDAY
) {
val earliestAdvance = adjustNominalDate(startDate, NonWorkdayPolicy.ADVANCE_PREV_WORKDAY, isWorkday)
?: startDate
if (earliestAdvance.isAfter(fromDate)) earliestAdvance else fromDate
} else {
startDate
}
} else {
fromDate
}

for (offset in 0..MAX_SEARCH_STEPS) {
val candidate = searchStart.plusDays(offset.toLong())
if (occursOn(item, candidate, isWorkday)) {
return candidate
}
}
return null
}

/**

获取某一日的待办展示列表（含当日发生 + 一次性逾期滚存到 today），自动按优先级排序。
*/
fun buildDailyEntries(
items: List<TodoMemoItem>,
queryDate: LocalDate,
isWorkday: (LocalDate) -> Boolean,
today: LocalDate = LocalDate.now()
): List<DailyTodoEntry> {
val entries = ArrayList<DailyTodoEntry>()
for (item in items) {
if (item.archived || item.type != TodoItemType.TIMED_TODO) continue
val occurs = occursOn(item, queryDate, isWorkday)
val overdue = if (!item.isRecurring && !item.completed && queryDate == today) {
overdueDaysOn(item, today, isWorkday)
} else {
0
}
val rolledOver = !occurs && overdue > 0
if (occurs || rolledOver) {
entries.add(
DailyTodoEntry(
item = item,
displayDate = queryDate,
isCompleted = item.isCompletedOn(queryDate),
overdueDays = overdue,
isRolledOver = rolledOver
)
)
}
}
return entries.sortedWith(
compareBy<DailyTodoEntry> { it.isCompleted }
.thenByDescending { it.item.pinned }
.thenByDescending { it.overdueDays }
.thenBy { it.item.dueHour ?: 24 }
.thenBy { it.item.dueMinute ?: 60 }
.thenByDescending { it.item.createdAtEpochMs }
)
}

/**

小组件日历月视图专用：计算 [yearMonth] 内有待办的日期集合。

@param onlyIncomplete true 时仅标记仍有未完成待办的日期（已完成日不显示圆点）

@param includeOverdueRolloverOnToday true 时将未完成的逾期一次性待办滚存标记到 [today]
*/
fun computeTodoDatesInMonth(
items: List<TodoMemoItem>,
yearMonth: YearMonth,
isWorkday: (LocalDate) -> Boolean,
today: LocalDate = LocalDate.now(),
onlyIncomplete: Boolean = true,
includeOverdueRolloverOnToday: Boolean = true
): Set<LocalDate> {
val activeTimed = items.filter { !it.archived && it.type == TodoItemType.TIMED_TODO }
if (activeTimed.isEmpty()) return emptySet()

val result = LinkedHashSet<LocalDate>()
val daysInMonth = yearMonth.lengthOfMonth()
for (day in 1..daysInMonth) {
val date = yearMonth.atDay(day)
val hasAny = activeTimed.any { item ->
val scheduled = occursOn(item, date, isWorkday) &&
(!onlyIncomplete || !item.isCompletedOn(date))
if (scheduled) {
true
} else {
includeOverdueRolloverOnToday &&
date == today &&
!item.isRecurring &&
!item.completed &&
overdueDaysOn(item, today, isWorkday) > 0
}
}
if (hasAny) {
result.add(date)
}
}
return result
}

// ---- 内部规则实现 ----

private fun isNominalDateForCalendarRule(
item: TodoMemoItem,
startDate: LocalDate,
candidate: LocalDate
): Boolean {
if (candidate.isBefore(startDate)) return false
return when (item.recurrenceRule) {
RecurrenceRule.DAILY -> true
RecurrenceRule.WEEKLY -> {
val allowedDays = if (item.weeklyDays.isEmpty()) {
setOf(startDate.dayOfWeek.value)
} else {
item.weeklyDays
}
candidate.dayOfWeek.value in allowedDays
}
RecurrenceRule.MONTHLY -> {
val ym = YearMonth.from(candidate)
val targetDay = startDate.dayOfMonth.coerceAtMost(ym.lengthOfMonth())
candidate.dayOfMonth == targetDay
}
RecurrenceRule.EVERY_N_DAYS -> {
val interval = item.intervalN.coerceAtLeast(1).toLong()
ChronoUnit.DAYS.between(startDate, candidate) % interval == 0L
}
else -> false
}
}

private fun matchesCalendarRuleWithPolicy(
item: TodoMemoItem,
startDate: LocalDate,
targetDate: LocalDate,
isWorkday: (LocalDate) -> Boolean
): Boolean {
return when (item.nonWorkdayPolicy) {
NonWorkdayPolicy.AS_USUAL -> {
isNominalDateForCalendarRule(item, startDate, targetDate)
}

     NonWorkdayPolicy.SKIP -> {
         safeIsWorkday(targetDate, isWorkday) &&
             isNominalDateForCalendarRule(item, startDate, targetDate)
     }

     NonWorkdayPolicy.POSTPONE_NEXT_WORKDAY -> {
         if (!safeIsWorkday(targetDate, isWorkday)) {
             if (!isDefaultWeekday(targetDate) || hasAnyWorkdayWithinLimit(targetDate, isWorkday)) {
                 return false
             }
             return matchesPostponeWindow(item, startDate, targetDate, ::isDefaultWeekday)
         }
         matchesPostponeWindow(item, startDate, targetDate) { d -> safeIsWorkday(d, isWorkday) }
     }

     NonWorkdayPolicy.ADVANCE_PREV_WORKDAY -> {
         if (!safeIsWorkday(targetDate, isWorkday)) {
             if (!isDefaultWeekday(targetDate) || hasAnyWorkdayWithinLimit(targetDate, isWorkday)) {
                 return false
             }
             return matchesAdvanceWindow(item, startDate, targetDate, ::isDefaultWeekday)
         }
         matchesAdvanceWindow(item, startDate, targetDate) { d -> safeIsWorkday(d, isWorkday) }
     }
 }


}

/**

顺延窗口判定：若 targetDate 为工作日，则名义日期 d 顺延到 targetDate 当且仅当

d == targetDate 或 d 位于紧邻 targetDate 之前的连续非工作日区间内。
*/
private fun matchesPostponeWindow(
item: TodoMemoItem,
startDate: LocalDate,
targetDate: LocalDate,
effectiveWorkday: (LocalDate) -> Boolean
): Boolean {
if (isNominalDateForCalendarRule(item, startDate, targetDate)) return true
for (step in 1..MAX_SEARCH_STEPS) {
val prev = targetDate.minusDays(step.toLong())
if (effectiveWorkday(prev)) {
break
}
if (isNominalDateForCalendarRule(item, startDate, prev)) {
return true
}
if (prev.isBefore(startDate)) {
break
}
}
return false
}

/**

提前窗口判定：若 targetDate 为工作日，则名义日期 d 提前到 targetDate 当且仅当

d == targetDate 或 d 位于紧邻 targetDate 之后的连续非工作日区间内。
*/
private fun matchesAdvanceWindow(
item: TodoMemoItem,
startDate: LocalDate,
targetDate: LocalDate,
effectiveWorkday: (LocalDate) -> Boolean
): Boolean {
if (isNominalDateForCalendarRule(item, startDate, targetDate)) return true
for (step in 1..MAX_SEARCH_STEPS) {
val next = targetDate.plusDays(step.toLong())
if (effectiveWorkday(next)) {
break
}
if (isNominalDateForCalendarRule(item, startDate, next)) {
return true
}
}
return false
}

private fun matchesEveryNWorkdays(
startDate: LocalDate,
intervalN: Int,
targetDate: LocalDate,
isWorkday: (LocalDate) -> Boolean
): Boolean {
val interval = intervalN.coerceAtLeast(1)
val effectiveWorkday: (LocalDate) -> Boolean = if (!safeIsWorkday(targetDate, isWorkday)) {
if (!isDefaultWeekday(targetDate) || hasAnyWorkdayWithinLimit(targetDate, isWorkday)) {
return false
}
::isDefaultWeekday
} else {
{ d -> safeIsWorkday(d, isWorkday) }
}

 val anchor = if (effectiveWorkday(startDate)) {
     startDate
 } else {
     findNextWorkday(startDate, effectiveWorkday)
 }
 if (targetDate.isBefore(anchor)) return false
 if (targetDate == anchor) return true

 val spanDays = ChronoUnit.DAYS.between(anchor, targetDate)
 if (spanDays > MAX_EXACT_WORKDAY_SPAN_DAYS) {
     val fullWeeks = spanDays / 7L
     val remDays = (spanDays % 7L).toInt()
     var workdaysCount = fullWeeks * 5L
     for (i in 1..remDays) {
         if (isDefaultWeekday(anchor.plusDays(fullWeeks * 7L + i))) {
             workdaysCount++
         }
     }
     return workdaysCount % interval.toLong() == 0L
 }

 var workdayCount = 0
 var cur = anchor.plusDays(1)
 while (!cur.isAfter(targetDate)) {
     if (effectiveWorkday(cur)) {
         workdayCount++
     }
     cur = cur.plusDays(1)
 }
 return workdayCount % interval == 0


}

private fun hasAnyWorkdayWithinLimit(
origin: LocalDate,
isWorkday: (LocalDate) -> Boolean
): Boolean {
for (step in 0..MAX_SEARCH_STEPS) {
if (safeIsWorkday(origin.plusDays(step.toLong()), isWorkday)) {
return true
}
}
return false
}
}
