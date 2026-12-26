package com.nsj.workcalendar.guard.todo

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.nsj.workcalendar.guard.alarm.WorkAlarmScheduler
import com.nsj.workcalendar.guard.data.CalendarRepository
import com.nsj.workcalendar.guard.ui.MainActivity
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale

/**
 * 单个待办强提醒的精确触发计划（纯 JVM 数据模型，不依赖任何 Android API）。
 */
data class PlannedTodoAlarm(
    val todoId: String,
    val occurrenceDateIso: String,
    val triggerAtMillis: Long,
    val title: String,
    val detail: String,
    val leadTimeMinutes: Long
)

/**
 * 待办应用内强提醒纯函数计划器（纯 JVM 可测，不依赖 Context / AlarmManager）。
 *
 * 核心防漏规则：
 * 1. 仅调度 `type == TodoItemType.TIMED_TODO && !archived && reminderLevel == ReminderLevel.STRONG_ALARM`
 *    且已设置合法时间（`dueTimeOrNull() != null`）的待办；
 * 2. 一次性待办（ONCE）：`completed == true` 时绝不调度；取消勾选且触发时间仍在 `nowMillis` 之后则重新调度；
 * 3. 循环待办：检索下一次发生日时严格跳过所有已在 `completedDates` 中的日期（含提前 30 分钟 / 提前 1 天）；
 * 4. 触发前提供二次防线校验 [isAlarmStillValidForTrigger]，确保划掉/删除/归档/降级后绝不响铃。
 */
object TodoAlarmPlanner {

    /** 循环待办最大扫描天数（防死循环，同时覆盖 366 天最大间隔后的下一周期） */
    const val MAX_PLAN_SEARCH_DAYS = 370

    /**
     * 为全部待办条目生成应调度的精确触发计划列表（按触发时间升序排列）。
     *
     * @param excludeTriggeredOccurrence 刚刚触发过的 `(todoId, occurrenceDateIso)`，
     *        用于在闹钟刚响铃衔接下一次时避免系统时钟略微提前导致同一次发生重复响铃。
     */
    fun planAll(
        items: List<TodoMemoItem>,
        nowMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        isWorkday: (LocalDate) -> Boolean,
        excludeTriggeredOccurrence: Pair<String, String>? = null
    ): List<PlannedTodoAlarm> {
        if (items.isEmpty()) return emptyList()
        val result = ArrayList<PlannedTodoAlarm>()
        for (item in items) {
            val excludedDate = if (excludeTriggeredOccurrence != null &&
                excludeTriggeredOccurrence.first == item.id
            ) {
                excludeTriggeredOccurrence.second
            } else {
                null
            }
            val planned = planNextForItem(
                item = item,
                nowMillis = nowMillis,
                zoneId = zoneId,
                isWorkday = isWorkday,
                excludedOccurrenceDateIso = excludedDate
            )
            if (planned != null) {
                result.add(planned)
            }
        }
        return result.sortedWith(
            compareBy<PlannedTodoAlarm> { it.triggerAtMillis }
                .thenBy { it.todoId }
        )
    }

    /**
     * 计算单条待办的下一次精确触发计划；若不符合调度条件或无未来未完成触发点，返回 null。
     */
    fun planNextForItem(
        item: TodoMemoItem,
        nowMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        isWorkday: (LocalDate) -> Boolean,
        excludedOccurrenceDateIso: String? = null
    ): PlannedTodoAlarm? {
        if (item.type != TodoItemType.TIMED_TODO) return null
        if (item.archived) return null
        if (item.reminderLevel != ReminderLevel.STRONG_ALARM) return null
        val dueTime = item.dueTimeOrNull() ?: return null
        val startDate = item.startDateOrNull() ?: return null

        if (!item.isRecurring) {
            if (item.completed) return null
            val effectiveDate = TodoRecurrenceEngine.resolveOnceEffectiveDate(item, isWorkday)
                ?: return null
            val dateIso = effectiveDate.toString()
            if (excludedOccurrenceDateIso != null && dateIso == excludedOccurrenceDateIso) {
                return null
            }
            val triggerAtMillis = computeTriggerAtMillis(
                occurrenceDate = effectiveDate,
                dueTime = dueTime,
                leadTime = item.reminderLeadTime,
                zoneId = zoneId
            )
            if (triggerAtMillis <= nowMillis) return null
            return buildPlannedAlarm(item, effectiveDate, dueTime, triggerAtMillis)
        }

        val today = Instant.ofEpochMilli(nowMillis).atZone(zoneId).toLocalDate()
        val searchStart = resolveRecurringSearchStart(item, startDate, today, isWorkday)

        for (offset in 0..MAX_PLAN_SEARCH_DAYS) {
            val candidate = searchStart.plusDays(offset.toLong())
            if (!TodoRecurrenceEngine.occursOn(item, candidate, isWorkday)) continue
            val candidateIso = candidate.toString()
            if (item.completedDates.contains(candidateIso)) continue
            if (excludedOccurrenceDateIso != null && candidateIso == excludedOccurrenceDateIso) continue

            val triggerAtMillis = computeTriggerAtMillis(
                occurrenceDate = candidate,
                dueTime = dueTime,
                leadTime = item.reminderLeadTime,
                zoneId = zoneId
            )
            if (triggerAtMillis > nowMillis) {
                return buildPlannedAlarm(item, candidate, dueTime, triggerAtMillis)
            }
        }
        return null
    }

    /**
     * 广播接收器二次防线核验：确认待办依然存在、未归档、仍为强提醒、时间合法且该次发生未被划掉。
     */
    fun isAlarmStillValidForTrigger(
        item: TodoMemoItem?,
        occurrenceDateIso: String
    ): Boolean {
        if (item == null) return false
        if (item.type != TodoItemType.TIMED_TODO) return false
        if (item.archived) return false
        if (item.reminderLevel != ReminderLevel.STRONG_ALARM) return false
        if (item.dueTimeOrNull() == null) return false
        return if (item.isRecurring) {
            occurrenceDateIso.isNotBlank() && !item.completedDates.contains(occurrenceDateIso)
        } else {
            !item.completed
        }
    }

    /**
     * 计算某次发生的精确触发时间戳（完整处理跨零点、跨月、跨年、闰年与提前量偏移）。
     */
    fun computeTriggerAtMillis(
        occurrenceDate: LocalDate,
        dueTime: LocalTime,
        leadTime: ReminderLeadTime,
        zoneId: ZoneId
    ): Long {
        val dueDateTime = LocalDateTime.of(occurrenceDate, dueTime)
        val triggerDateTime = when (leadTime) {
            ReminderLeadTime.ON_TIME -> dueDateTime
            ReminderLeadTime.BEFORE_30_MIN -> dueDateTime.minusMinutes(30)
            ReminderLeadTime.BEFORE_1_DAY -> dueDateTime.minusDays(1)
        }
        return triggerDateTime.atZone(zoneId).toInstant().toEpochMilli()
    }

    /**
     * 构建全屏响铃界面与通知副标题展示文案。
     */
    fun buildDetailText(
        item: TodoMemoItem,
        occurrenceDateIso: String,
        dueTime: LocalTime? = item.dueTimeOrNull()
    ): String {
        val parts = ArrayList<String>(3)
        val timeText = dueTime?.let { String.format(Locale.US, "%02d:%02d", it.hour, it.minute) }.orEmpty()
        val dateAndTime = listOf(occurrenceDateIso.trim(), timeText)
            .filter { it.isNotEmpty() }
            .joinToString(" ")
        if (dateAndTime.isNotEmpty()) {
            parts.add("计划 $dateAndTime")
        }
        if (item.reminderLeadTime != ReminderLeadTime.ON_TIME) {
            parts.add(item.reminderLeadTime.label)
        }
        val cleanContent = item.content.trim()
        if (cleanContent.isNotEmpty()) {
            parts.add(cleanContent)
        }
        return parts.joinToString(" · ")
    }

    private fun resolveRecurringSearchStart(
        item: TodoMemoItem,
        startDate: LocalDate,
        today: LocalDate,
        isWorkday: (LocalDate) -> Boolean
    ): LocalDate {
        if (!today.isBefore(startDate)) return today
        return if (item.recurrenceRule.supportsNonWorkdayPolicy &&
            item.nonWorkdayPolicy == NonWorkdayPolicy.ADVANCE_PREV_WORKDAY
        ) {
            val earliestAdvance = TodoRecurrenceEngine.adjustNominalDate(
                nominalDate = startDate,
                policy = NonWorkdayPolicy.ADVANCE_PREV_WORKDAY,
                isWorkday = isWorkday
            ) ?: startDate
            if (earliestAdvance.isAfter(today)) earliestAdvance else today
        } else {
            startDate
        }
    }

    private fun buildPlannedAlarm(
        item: TodoMemoItem,
        occurrenceDate: LocalDate,
        dueTime: LocalTime,
        triggerAtMillis: Long
    ): PlannedTodoAlarm {
        val occurrenceIso = occurrenceDate.toString()
        val cleanTitle = item.title.trim().ifEmpty { "待办提醒" }
        return PlannedTodoAlarm(
            todoId = item.id,
            occurrenceDateIso = occurrenceIso,
            triggerAtMillis = triggerAtMillis,
            title = cleanTitle,
            detail = buildDetailText(item, occurrenceIso, dueTime),
            leadTimeMinutes = item.reminderLeadTime.offsetMinutes
        )
    }
}

/**
 * 待办应用内全屏闹钟调度器（与 WorkAlarmScheduler 同级精确度，requestCode 严格隔离在 700_000..799_999）。
 *
 * 确定性防残留机制：
 * - 专属 SharedPreferences 持久化记录已注册的全部主闹钟与贪睡闹钟 requestCode；
 * - 每次 [rescheduleAll] 先全量取消旧主闹钟 PendingIntent 并清理已失效待办的贪睡 PendingIntent，
 *   再按 [TodoAlarmPlanner] 输出的最新计划重新注册并原子写回注册表，杜绝幽灵闹钟。
 */
object TodoAlarmScheduler {

    const val ACTION_TODO_ALARM_RING = "com.nsj.workcalendar.guard.TODO_ALARM_RING"
    const val EXTRA_TODO_ID = "extra_todo_alarm_id"
    const val EXTRA_OCCURRENCE_DATE = "extra_todo_alarm_occurrence_date"
    const val EXTRA_TODO_TITLE = "extra_todo_alarm_title"
    const val EXTRA_TODO_DETAIL = "extra_todo_alarm_detail"
    const val EXTRA_IS_SNOOZE = "extra_todo_alarm_is_snooze"

    private const val PREFS_NAME = "nsj_todo_alarm_registry"
    private const val KEY_REGISTERED_MAIN_CODES = "registered_main_req_codes"
    private const val KEY_REGISTERED_SNOOZE_ENTRIES = "registered_snooze_entries"

    // 专用隔离区间 700_000..799_999（完全错开 WorkAlarmScheduler 与 GuardAlarmReceiver）
    const val MAIN_REQ_BASE = 700_000
    const val MAIN_REQ_RANGE = 50_000       // 700_000..749_999：主提醒广播
    private const val SNOOZE_REQ_BASE = 750_000
    private const val SNOOZE_REQ_RANGE = 30_000 // 750_000..779_999：贪睡广播
    private const val SHOW_INTENT_BASE = 780_000
    private const val SHOW_INTENT_RANGE = 20_000 // 780_000..799_999：AlarmClockInfo 展示入口

    private val registryLock = Any()

    /**
     * 根据 todoId 计算确定性的主提醒 requestCode（恒落在 700_000..749_999）。
     */
    fun computeRequestCode(todoId: String): Int {
        val offset = (todoId.hashCode() and 0x7FFFFFFF) % MAIN_REQ_RANGE
        return MAIN_REQ_BASE + offset
    }

    /**
     * 根据 todoId 计算贪睡提醒 requestCode（恒落在 750_000..779_999）。
     */
    fun computeSnoozeRequestCode(todoId: String): Int {
        val offset = (todoId.hashCode() and 0x7FFFFFFF) % SNOOZE_REQ_RANGE
        return SNOOZE_REQ_BASE + offset
    }

    /**
     * 全量重排所有待办应用内强提醒：
     * 1. 先取消全部历史已注册的主闹钟 PendingIntent；
     * 2. 检查历史贪睡闹钟：若对应待办已划掉、删除、归档或不再是强提醒，立即取消；
     * 3. 基于最新待办数据与工作日历重新计算计划并逐条注册，持久化新的 requestCode 集合。
     */
    fun rescheduleAll(
        context: Context,
        nowMillis: Long = System.currentTimeMillis(),
        excludeTriggeredOccurrence: Pair<String, String>? = null
    ) {
        val appContext = context.applicationContext ?: context
        synchronized(registryLock) {
            val am = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

            // 1. 全量取消旧主闹钟
            val oldMainCodes = prefs.getStringSet(KEY_REGISTERED_MAIN_CODES, emptySet()).orEmpty()
            for (codeStr in oldMainCodes) {
                val reqCode = codeStr.toIntOrNull() ?: continue
                cancelByRequestCode(appContext, am, reqCode)
            }

            // 2. 读取最新待办与工作日历
            val store = TodoMemoStore.getInstance(appContext)
            val allItems = store.getAll(includeArchived = true)
            val itemsById = allItems.associateBy { it.id }
            val repo = CalendarRepository(appContext)
            val isWorkday = store.getCachedWorkdayPredicate(repo)

            // 3. 清理已失效或已过期的贪睡闹钟（防止划掉待办后贪睡闹钟依然响铃）
            pruneInvalidSnoozesLocked(appContext, am, prefs, itemsById, nowMillis)

            // 4. 计算最新触发计划并重新注册
            val plans = TodoAlarmPlanner.planAll(
                items = allItems,
                nowMillis = nowMillis,
                zoneId = ZoneId.systemDefault(),
                isWorkday = isWorkday,
                excludeTriggeredOccurrence = excludeTriggeredOccurrence
            )

            val newMainCodes = HashSet<String>(plans.size)
            val usedCodes = HashSet<Int>(plans.size)
            for (plan in plans) {
                var reqCode = computeRequestCode(plan.todoId)
                var probes = 0
                while (!usedCodes.add(reqCode) && probes < MAIN_REQ_RANGE) {
                    reqCode = MAIN_REQ_BASE + ((reqCode - MAIN_REQ_BASE + 1) % MAIN_REQ_RANGE)
                    probes++
                }
                val ringPi = buildRingPendingIntent(
                    context = appContext,
                    requestCode = reqCode,
                    todoId = plan.todoId,
                    occurrenceDateIso = plan.occurrenceDateIso,
                    title = plan.title,
                    detail = plan.detail,
                    isSnooze = false
                )
                val showPi = buildShowPendingIntent(
                    context = appContext,
                    seedCode = reqCode,
                    occurrenceDateIso = plan.occurrenceDateIso
                )
                scheduleExactOrFallback(appContext, am, plan.triggerAtMillis, showPi, ringPi)
                newMainCodes.add(reqCode.toString())
            }

            prefs.edit()
                .putStringSet(KEY_REGISTERED_MAIN_CODES, newMainCodes)
                .apply()
        }
    }

    /**
     * 彻底取消本应用注册的全部待办主闹钟与贪睡闹钟，并清空注册表。
     */
    fun cancelAll(context: Context) {
        val appContext = context.applicationContext ?: context
        synchronized(registryLock) {
            val am = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

            val oldMainCodes = prefs.getStringSet(KEY_REGISTERED_MAIN_CODES, emptySet()).orEmpty()
            for (codeStr in oldMainCodes) {
                val reqCode = codeStr.toIntOrNull() ?: continue
                cancelByRequestCode(appContext, am, reqCode)
            }

            val oldSnoozes = prefs.getStringSet(KEY_REGISTERED_SNOOZE_ENTRIES, emptySet()).orEmpty()
            for (entry in oldSnoozes) {
                val parsed = parseSnoozeEntry(entry) ?: continue
                cancelByRequestCode(appContext, am, parsed.requestCode)
            }

            prefs.edit()
                .putStringSet(KEY_REGISTERED_MAIN_CODES, emptySet())
                .putStringSet(KEY_REGISTERED_SNOOZE_ENTRIES, emptySet())
                .apply()
        }
    }

    /**
     * 为指定待办安排稍后提醒（贪睡），使用独立区间 750_000..779_999 并记录至注册表；
     * 若用户在贪睡期间将待办划掉或删除，[rescheduleAll] 与 [TodoAlarmReceiver] 双重防线均会取消之。
     */
    fun scheduleSnooze(
        context: Context,
        todoId: String,
        occurrenceDateIso: String,
        title: String,
        detail: String,
        minutes: Int = 5
    ) {
        val cleanId = todoId.trim()
        if (cleanId.isEmpty()) return
        val appContext = context.applicationContext ?: context
        synchronized(registryLock) {
            val am = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

            val safeMinutes = minutes.coerceIn(1, 60)
            val triggerMillis = System.currentTimeMillis() + safeMinutes * 60_000L
            val snoozeReqCode = computeSnoozeRequestCode(cleanId)
            val cleanTitle = title.removeSuffix(" (小睡)").trim().ifBlank { "待办提醒" }

            val ringPi = buildRingPendingIntent(
                context = appContext,
                requestCode = snoozeReqCode,
                todoId = cleanId,
                occurrenceDateIso = occurrenceDateIso,
                title = "$cleanTitle (小睡)",
                detail = detail,
                isSnooze = true
            )
            val showPi = buildShowPendingIntent(
                context = appContext,
                seedCode = snoozeReqCode,
                occurrenceDateIso = occurrenceDateIso
            )
            scheduleExactOrFallback(appContext, am, triggerMillis, showPi, ringPi)

            val updatedSnoozes = HashSet(
                prefs.getStringSet(KEY_REGISTERED_SNOOZE_ENTRIES, emptySet()).orEmpty()
            )
            updatedSnoozes.removeAll { raw ->
                parseSnoozeEntry(raw)?.requestCode == snoozeReqCode
            }
            updatedSnoozes.add(
                encodeSnoozeEntry(
                    requestCode = snoozeReqCode,
                    triggerAtMillis = triggerMillis,
                    occurrenceDateIso = occurrenceDateIso,
                    todoId = cleanId
                )
            )
            prefs.edit()
                .putStringSet(KEY_REGISTERED_SNOOZE_ENTRIES, updatedSnoozes)
                .apply()
        }
    }

    private data class SnoozeRecord(
        val requestCode: Int,
        val triggerAtMillis: Long,
        val occurrenceDateIso: String,
        val todoId: String
    )

    private fun encodeSnoozeEntry(
        requestCode: Int,
        triggerAtMillis: Long,
        occurrenceDateIso: String,
        todoId: String
    ): String = "$requestCode|$triggerAtMillis|$occurrenceDateIso|$todoId"

    private fun parseSnoozeEntry(raw: String): SnoozeRecord? {
        val parts = raw.split("|", limit = 4)
        if (parts.size < 4) return null
        val reqCode = parts[0].toIntOrNull() ?: return null
        val triggerMs = parts[1].toLongOrNull() ?: return null
        return SnoozeRecord(
            requestCode = reqCode,
            triggerAtMillis = triggerMs,
            occurrenceDateIso = parts[2],
            todoId = parts[3]
        )
    }

    private fun pruneInvalidSnoozesLocked(
        context: Context,
        am: AlarmManager,
        prefs: android.content.SharedPreferences,
        itemsById: Map<String, TodoMemoItem>,
        nowMillis: Long
    ) {
        val existing = prefs.getStringSet(KEY_REGISTERED_SNOOZE_ENTRIES, emptySet()).orEmpty()
        if (existing.isEmpty()) return
        val kept = HashSet<String>()
        var changed = false
        for (raw in existing) {
            val rec = parseSnoozeEntry(raw)
            if (rec == null) {
                changed = true
                continue
            }
            val item = itemsById[rec.todoId]
            val stillValid = rec.triggerAtMillis > nowMillis &&
                TodoAlarmPlanner.isAlarmStillValidForTrigger(item, rec.occurrenceDateIso)
            if (stillValid) {
                kept.add(raw)
            } else {
                cancelByRequestCode(context, am, rec.requestCode)
                changed = true
            }
        }
        if (changed) {
            prefs.edit()
                .putStringSet(KEY_REGISTERED_SNOOZE_ENTRIES, kept)
                .apply()
        }
    }

    private fun cancelByRequestCode(context: Context, am: AlarmManager, requestCode: Int) {
        val intent = Intent(context, TodoAlarmReceiver::class.java).apply {
            action = ACTION_TODO_ALARM_RING
        }
        val pi = PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (pi != null) {
            am.cancel(pi)
            pi.cancel()
        }
    }

    private fun buildRingPendingIntent(
        context: Context,
        requestCode: Int,
        todoId: String,
        occurrenceDateIso: String,
        title: String,
        detail: String,
        isSnooze: Boolean
    ): PendingIntent {
        val intent = Intent(context, TodoAlarmReceiver::class.java).apply {
            action = ACTION_TODO_ALARM_RING
            putExtra(EXTRA_TODO_ID, todoId)
            putExtra(EXTRA_OCCURRENCE_DATE, occurrenceDateIso)
            putExtra(EXTRA_TODO_TITLE, title)
            putExtra(EXTRA_TODO_DETAIL, detail)
            putExtra(EXTRA_IS_SNOOZE, isSnooze)
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildShowPendingIntent(
        context: Context,
        seedCode: Int,
        occurrenceDateIso: String
    ): PendingIntent {
        val showReqCode = SHOW_INTENT_BASE + ((seedCode and 0x7FFFFFFF) % SHOW_INTENT_RANGE)
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_OPEN_TAB, MainActivity.TAB_TODO)
            if (occurrenceDateIso.isNotBlank()) {
                putExtra(MainActivity.EXTRA_TODO_DATE, occurrenceDateIso)
            }
        }
        return PendingIntent.getActivity(
            context,
            showReqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun scheduleExactOrFallback(
        context: Context,
        am: AlarmManager,
        triggerMillis: Long,
        showPi: PendingIntent,
        ringPi: PendingIntent
    ) {
        if (WorkAlarmScheduler.canScheduleExact(context)) {
            try {
                val clockInfo = AlarmManager.AlarmClockInfo(triggerMillis, showPi)
                am.setAlarmClock(clockInfo, ringPi)
                return
            } catch (_: SecurityException) {
                try {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMillis, ringPi)
                    return
                } catch (_: SecurityException) {
                }
            }
        }
        try {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMillis, ringPi)
        } catch (_: SecurityException) {
        }
    }
}
