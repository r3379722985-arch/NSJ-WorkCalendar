package com.nsj.workcalendar.guard.todo

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeParseException
import java.util.Locale
import java.util.UUID

/**
 * 备忘录与待办条目双模式：
 * - TIMED_TODO：绑定日期/时间/循环规则的定时待办
 * - PINNED_NOTE：无日期约束的置顶便签
 */
enum class TodoItemType(val code: String, val label: String) {
    TIMED_TODO("TIMED_TODO", "定时待办"),
    PINNED_NOTE("PINNED_NOTE", "置顶便签");

    companion object {
        fun fromCode(code: String): TodoItemType =
            entries.firstOrNull { it.code == code } ?: TIMED_TODO

        fun fromCodeOrNull(code: String): TodoItemType? =
            entries.firstOrNull { it.code == code }
    }
}

/**
 * 3 种轻量色标标签（使用纯 Int ARGB 常量，兼容 JVM 单元测试与 Android UI）。
 */
enum class TodoTag(
    val code: String,
    val label: String,
    val colorInt: Int,
    val bgColorInt: Int,
    val colorHex: String
) {
    WORK(
        code = "WORK",
        label = "工作",
        colorInt = 0xFF2563EB.toInt(),
        bgColorInt = 0x1A2563EB,
        colorHex = "#2563EB"
    ),
    LIFE(
        code = "LIFE",
        label = "生活",
        colorInt = 0xFF059669.toInt(),
        bgColorInt = 0x1A059669,
        colorHex = "#059669"
    ),
    IMPORTANT(
        code = "IMPORTANT",
        label = "重要",
        colorInt = 0xFFE11D48.toInt(),
        bgColorInt = 0x1AE11D48,
        colorHex = "#E11D48"
    );

    companion object {
        fun fromCode(code: String): TodoTag =
            entries.firstOrNull { it.code == code } ?: WORK

        fun fromCodeOrNull(code: String): TodoTag? =
            entries.firstOrNull { it.code == code }
    }
}

/**
 * 10 种待办循环规则。
 */
enum class RecurrenceRule(
    val code: String,
    val label: String,
    val usesIntervalN: Boolean = false,
    val usesMonthlyNth: Boolean = false
) {
    ONCE("ONCE", "仅一次"),
    DAILY("DAILY", "每天"),
    WEEKLY("WEEKLY", "每周"),
    MONTHLY("MONTHLY", "每月"),
    EVERY_N_DAYS("EVERY_N_DAYS", "每 N 天", usesIntervalN = true),
    EVERY_N_WORKDAYS("EVERY_N_WORKDAYS", "每 N 个工作日", usesIntervalN = true),
    WORKDAYS_ONLY("WORKDAYS_ONLY", "仅工作日"),
    RESTDAYS_ONLY("RESTDAYS_ONLY", "仅休息日"),
    MONTHLY_NTH_WORKDAY("MONTHLY_NTH_WORKDAY", "每月第 N 个工作日", usesMonthlyNth = true),
    MONTHLY_LAST_WORKDAY("MONTHLY_LAST_WORKDAY", "每月最后一个工作日");

    val isRecurring: Boolean
        get() = this != ONCE

    /**
     * 是否适用非工作日顺延/提前/跳过策略（本身已按工作日或休息日定义的规则不二次偏移）。
     */
    val supportsNonWorkdayPolicy: Boolean
        get() = when (this) {
            ONCE, DAILY, WEEKLY, MONTHLY, EVERY_N_DAYS -> true
            EVERY_N_WORKDAYS, WORKDAYS_ONLY, RESTDAYS_ONLY,
            MONTHLY_NTH_WORKDAY, MONTHLY_LAST_WORKDAY -> false
        }

    companion object {
        fun fromCode(code: String): RecurrenceRule =
            entries.firstOrNull { it.code == code } ?: ONCE

        fun fromCodeOrNull(code: String): RecurrenceRule? =
            entries.firstOrNull { it.code == code }
    }
}

/**
 * 4 种非工作日处理策略。
 */
enum class NonWorkdayPolicy(val code: String, val label: String) {
    POSTPONE_NEXT_WORKDAY("POSTPONE_NEXT_WORKDAY", "顺延至下一工作日"),
    ADVANCE_PREV_WORKDAY("ADVANCE_PREV_WORKDAY", "提前至上一工作日"),
    SKIP("SKIP", "非工作日跳过"),
    AS_USUAL("AS_USUAL", "照常执行");

    companion object {
        fun fromCode(code: String): NonWorkdayPolicy =
            entries.firstOrNull { it.code == code } ?: AS_USUAL

        fun fromCodeOrNull(code: String): NonWorkdayPolicy? =
            entries.firstOrNull { it.code == code }
    }
}

/**
 * 提醒级别：无提醒 / 普通提醒 / 强提醒（调用系统闹钟）。
 */
enum class ReminderLevel(val code: String, val label: String) {
    NONE("NONE", "不提醒"),
    NORMAL("NORMAL", "普通提醒"),
    STRONG_ALARM("STRONG_ALARM", "强提醒(系统闹钟)");

    companion object {
        fun fromCode(code: String): ReminderLevel =
            entries.firstOrNull { it.code == code } ?: NONE

        fun fromCodeOrNull(code: String): ReminderLevel? =
            entries.firstOrNull { it.code == code }
    }
}

/**
 * 预提醒时间偏移。
 */
enum class ReminderLeadTime(
    val code: String,
    val label: String,
    val offsetMinutes: Long
) {
    ON_TIME("ON_TIME", "准点", 0L),
    BEFORE_30_MIN("BEFORE_30_MIN", "提前 30 分钟", 30L),
    BEFORE_1_DAY("BEFORE_1_DAY", "提前 1 天", 24L * 60L);

    companion object {
        fun fromCode(code: String): ReminderLeadTime =
            entries.firstOrNull { it.code == code } ?: ON_TIME

        fun fromCodeOrNull(code: String): ReminderLeadTime? =
            entries.firstOrNull { it.code == code }
    }
}

/**
 * 备忘录 / 待办核心数据实体（纯 org.json 序列化，无第三方依赖）。
 */
data class TodoMemoItem(
    val id: String = UUID.randomUUID().toString(),
    val type: TodoItemType = TodoItemType.TIMED_TODO,
    val title: String,
    val content: String = "",
    val tag: TodoTag = TodoTag.WORK,
    val pinned: Boolean = false,
    val startDateIso: String? = null,
    val dueHour: Int? = null,
    val dueMinute: Int? = null,
    val recurrenceRule: RecurrenceRule = RecurrenceRule.ONCE,
    val intervalN: Int = 1,
    val weeklyDays: Set<Int> = emptySet(),
    val nonWorkdayPolicy: NonWorkdayPolicy = NonWorkdayPolicy.AS_USUAL,
    val reminderLevel: ReminderLevel = ReminderLevel.NONE,
    val reminderLeadTime: ReminderLeadTime = ReminderLeadTime.ON_TIME,
    val completed: Boolean = false,
    val completedDates: Set<String> = emptySet(),
    val completedAtEpochMs: Long? = null,
    val archived: Boolean = false,
    val archivedAtEpochMs: Long? = null,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
    val updatedAtEpochMs: Long = System.currentTimeMillis()
) {
    val isRecurring: Boolean
        get() = type == TodoItemType.TIMED_TODO && recurrenceRule.isRecurring

    val isEffectivePinned: Boolean
        get() = pinned || type == TodoItemType.PINNED_NOTE

    fun startDateOrNull(): LocalDate? {
        val raw = startDateIso?.trim().orEmpty()
        if (raw.isEmpty()) return null
        return try {
            LocalDate.parse(raw)
        } catch (_: DateTimeParseException) {
            null
        }
    }

    fun dueTimeOrNull(): LocalTime? {
        val h = dueHour ?: return null
        val m = dueMinute ?: 0
        if (h !in 0..23 || m !in 0..59) return null
        return LocalTime.of(h, m)
    }

    fun formatDueTime(): String {
        val t = dueTimeOrNull() ?: return ""
        return String.format(Locale.US, "%02d:%02d", t.hour, t.minute)
    }

    /**
     * 判断该条目在指定日期是否已完成：
     * - 周期性任务按 completedDates 独立记录每一天，跨天自动为未完成；
     * - 一次性待办与置顶便签以 completed 布尔值为准。
     */
    fun isCompletedOn(date: LocalDate): Boolean =
        if (isRecurring) {
            completedDates.contains(date.toString())
        } else {
            completed
        }

    /**
     * 是否已满足自动归档条件（仅已完成且非周期性条目，完成时长达到 thresholdDays 天）。
     */
    fun isEligibleForAutoArchive(
        nowEpochMs: Long,
        thresholdDays: Long = AUTO_ARCHIVE_DEFAULT_DAYS
    ): Boolean {
        if (archived || isRecurring || !completed) return false
        val doneAt = completedAtEpochMs ?: return false
        val thresholdMs = thresholdDays.coerceAtLeast(1L) * MILLIS_PER_DAY
        return (nowEpochMs - doneAt) >= thresholdMs
    }

    fun normalized(): TodoMemoItem {
        val cleanInterval = intervalN.coerceIn(1, 366)
        val cleanWeekly = weeklyDays.filter { it in 1..7 }.toSet()
        val cleanHour = dueHour?.coerceIn(0, 23)
        val cleanMinute = if (cleanHour != null) (dueMinute ?: 0).coerceIn(0, 59) else null
        return if (type == TodoItemType.PINNED_NOTE) {
            copy(
                title = title.trim(),
                content = content,
                pinned = true,
                startDateIso = null,
                dueHour = null,
                dueMinute = null,
                recurrenceRule = RecurrenceRule.ONCE,
                intervalN = 1,
                weeklyDays = emptySet(),
                nonWorkdayPolicy = NonWorkdayPolicy.AS_USUAL,
                reminderLevel = ReminderLevel.NONE
            )
        } else {
            copy(
                title = title.trim(),
                intervalN = cleanInterval,
                weeklyDays = cleanWeekly,
                dueHour = cleanHour,
                dueMinute = cleanMinute,
                completed = if (recurrenceRule.isRecurring) false else completed
            )
        }
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("type", type.code)
        put("title", title)
        put("content", content)
        put("tag", tag.code)
        put("pinned", pinned)
        if (!startDateIso.isNullOrBlank()) put("startDateIso", startDateIso)
        if (dueHour != null) put("dueHour", dueHour)
        if (dueMinute != null) put("dueMinute", dueMinute)
        put("recurrenceRule", recurrenceRule.code)
        put("intervalN", intervalN)
        if (weeklyDays.isNotEmpty()) {
            val arr = JSONArray()
            weeklyDays.sorted().forEach { arr.put(it) }
            put("weeklyDays", arr)
        }
        put("nonWorkdayPolicy", nonWorkdayPolicy.code)
        put("reminderLevel", reminderLevel.code)
        put("reminderLeadTime", reminderLeadTime.code)
        put("completed", completed)
        if (completedDates.isNotEmpty()) {
            val arr = JSONArray()
            completedDates.sorted().forEach { arr.put(it) }
            put("completedDates", arr)
        }
        if (completedAtEpochMs != null) put("completedAtEpochMs", completedAtEpochMs)
        put("archived", archived)
        if (archivedAtEpochMs != null) put("archivedAtEpochMs", archivedAtEpochMs)
        put("createdAtEpochMs", createdAtEpochMs)
        put("updatedAtEpochMs", updatedAtEpochMs)
    }

    companion object {
        const val AUTO_ARCHIVE_DEFAULT_DAYS = 30L
        const val MILLIS_PER_DAY = 86_400_000L

        /**
         * 严格反序列化（用于导入校验）：缺失关键字段、枚举非法或日期损坏时抛出 IllegalArgumentException。
         */
        fun fromJsonStrict(obj: JSONObject): TodoMemoItem {
            val id = obj.optNullableString("id")?.trim()
                ?: throw IllegalArgumentException("条目缺少有效的 id")
            if (id.isEmpty()) throw IllegalArgumentException("条目 id 不能为空")

            val title = obj.optNullableString("title")?.trim()
                ?: throw IllegalArgumentException("条目缺少有效的 title")
            if (title.isEmpty()) throw IllegalArgumentException("条目 title 不能为空")

            val typeCode = obj.optNullableString("type") ?: TodoItemType.TIMED_TODO.code
            val type = TodoItemType.fromCodeOrNull(typeCode)
                ?: throw IllegalArgumentException("未知的条目类型: $typeCode")

            val tagCode = obj.optNullableString("tag") ?: TodoTag.WORK.code
            val tag = TodoTag.fromCodeOrNull(tagCode)
                ?: throw IllegalArgumentException("未知的标签类型: $tagCode")

            val ruleCode = obj.optNullableString("recurrenceRule") ?: RecurrenceRule.ONCE.code
            val rule = RecurrenceRule.fromCodeOrNull(ruleCode)
                ?: throw IllegalArgumentException("未知的循环规则: $ruleCode")

            val policyCode = obj.optNullableString("nonWorkdayPolicy") ?: NonWorkdayPolicy.AS_USUAL.code
            val policy = NonWorkdayPolicy.fromCodeOrNull(policyCode)
                ?: throw IllegalArgumentException("未知的非工作日策略: $policyCode")

            val reminderCode = obj.optNullableString("reminderLevel") ?: ReminderLevel.NONE.code
            val reminderLevel = ReminderLevel.fromCodeOrNull(reminderCode)
                ?: throw IllegalArgumentException("未知的提醒级别: $reminderCode")

            val leadCode = obj.optNullableString("reminderLeadTime") ?: ReminderLeadTime.ON_TIME.code
            val leadTime = ReminderLeadTime.fromCodeOrNull(leadCode)
                ?: throw IllegalArgumentException("未知的预提醒偏移: $leadCode")

            val startDateIso = obj.optNullableString("startDateIso")?.trim()
            if (startDateIso != null) {
                try {
                    LocalDate.parse(startDateIso)
                } catch (e: DateTimeParseException) {
                    throw IllegalArgumentException("日期格式无效: $startDateIso", e)
                }
            }

            val dueHour = obj.optNullableIntStrict("dueHour")
            val dueMinute = obj.optNullableIntStrict("dueMinute")
            if (dueHour != null && dueHour !in 0..23) {
                throw IllegalArgumentException("小时超出范围 (0..23): $dueHour")
            }
            if (dueMinute != null && dueMinute !in 0..59) {
                throw IllegalArgumentException("分钟超出范围 (0..59): $dueMinute")
            }

            val intervalN = if (obj.has("intervalN") && !obj.isNull("intervalN")) {
                obj.getInt("intervalN").also {
                    if (it < 1 || it > 366) {
                        throw IllegalArgumentException("间隔 N 超出范围 (1..366): $it")
                    }
                }
            } else {
                1
            }

            val weeklyDays = LinkedHashSet<Int>()
            if (obj.has("weeklyDays") && !obj.isNull("weeklyDays")) {
                val arr = obj.getJSONArray("weeklyDays")
                for (i in 0 until arr.length()) {
                    val d = arr.getInt(i)
                    if (d !in 1..7) throw IllegalArgumentException("星期值超出范围 (1..7): $d")
                    weeklyDays.add(d)
                }
            }

            val completedDates = LinkedHashSet<String>()
            if (obj.has("completedDates") && !obj.isNull("completedDates")) {
                val arr = obj.getJSONArray("completedDates")
                for (i in 0 until arr.length()) {
                    val dStr = arr.getString(i).trim()
                    try {
                        LocalDate.parse(dStr)
                    } catch (e: DateTimeParseException) {
                        throw IllegalArgumentException("完成日期格式无效: $dStr", e)
                    }
                    completedDates.add(dStr)
                }
            }

            val now = System.currentTimeMillis()
            return TodoMemoItem(
                id = id,
                type = type,
                title = title,
                content = obj.optNullableString("content") ?: "",
                tag = tag,
                pinned = obj.optBoolean("pinned", type == TodoItemType.PINNED_NOTE),
                startDateIso = startDateIso,
                dueHour = dueHour,
                dueMinute = dueMinute,
                recurrenceRule = rule,
                intervalN = intervalN,
                weeklyDays = weeklyDays,
                nonWorkdayPolicy = policy,
                reminderLevel = reminderLevel,
                reminderLeadTime = leadTime,
                completed = obj.optBoolean("completed", false),
                completedDates = completedDates,
                completedAtEpochMs = obj.optNullableLongStrict("completedAtEpochMs"),
                archived = obj.optBoolean("archived", false),
                archivedAtEpochMs = obj.optNullableLongStrict("archivedAtEpochMs"),
                createdAtEpochMs = obj.optNullableLongStrict("createdAtEpochMs") ?: now,
                updatedAtEpochMs = obj.optNullableLongStrict("updatedAtEpochMs") ?: now
            ).normalized()
        }

        /**
         * 宽容反序列化（用于本地持久化读取时兼容历史字段）。
         */
        fun fromJsonLenient(obj: JSONObject): TodoMemoItem? {
            return try {
                val id = obj.optNullableString("id")?.trim().orEmpty()
                val title = obj.optNullableString("title")?.trim().orEmpty()
                if (id.isEmpty() || title.isEmpty()) return null

                val type = TodoItemType.fromCode(obj.optNullableString("type") ?: TodoItemType.TIMED_TODO.code)
                val tag = TodoTag.fromCode(obj.optNullableString("tag") ?: TodoTag.WORK.code)
                val rule = RecurrenceRule.fromCode(obj.optNullableString("recurrenceRule") ?: RecurrenceRule.ONCE.code)
                val policy = NonWorkdayPolicy.fromCode(obj.optNullableString("nonWorkdayPolicy") ?: NonWorkdayPolicy.AS_USUAL.code)
                val reminderLevel = ReminderLevel.fromCode(obj.optNullableString("reminderLevel") ?: ReminderLevel.NONE.code)
                val leadTime = ReminderLeadTime.fromCode(obj.optNullableString("reminderLeadTime") ?: ReminderLeadTime.ON_TIME.code)

                val rawDate = obj.optNullableString("startDateIso")?.trim()
                val validDate = rawDate?.takeIf {
                    try {
                        LocalDate.parse(it)
                        true
                    } catch (_: Exception) {
                        false
                    }
                }

                val weeklyDays = LinkedHashSet<Int>()
                obj.optJSONArray("weeklyDays")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val v = arr.optInt(i, -1)
                        if (v in 1..7) weeklyDays.add(v)
                    }
                }

                val completedDates = LinkedHashSet<String>()
                obj.optJSONArray("completedDates")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val s = arr.optString(i, "").trim()
                        if (s.isNotEmpty()) {
                            try {
                                LocalDate.parse(s)
                                completedDates.add(s)
                            } catch (_: Exception) {
                            }
                        }
                    }
                }

                val now = System.currentTimeMillis()
                TodoMemoItem(
                    id = id,
                    type = type,
                    title = title,
                    content = obj.optNullableString("content") ?: "",
                    tag = tag,
                    pinned = obj.optBoolean("pinned", type == TodoItemType.PINNED_NOTE),
                    startDateIso = validDate,
                    dueHour = obj.optNullableIntLenient("dueHour")?.coerceIn(0, 23),
                    dueMinute = obj.optNullableIntLenient("dueMinute")?.coerceIn(0, 59),
                    recurrenceRule = rule,
                    intervalN = obj.optInt("intervalN", 1).coerceIn(1, 366),
                    weeklyDays = weeklyDays,
                    nonWorkdayPolicy = policy,
                    reminderLevel = reminderLevel,
                    reminderLeadTime = leadTime,
                    completed = obj.optBoolean("completed", false),
                    completedDates = completedDates,
                    completedAtEpochMs = obj.optNullableLongLenient("completedAtEpochMs"),
                    archived = obj.optBoolean("archived", false),
                    archivedAtEpochMs = obj.optNullableLongLenient("archivedAtEpochMs"),
                    createdAtEpochMs = obj.optNullableLongLenient("createdAtEpochMs") ?: now,
                    updatedAtEpochMs = obj.optNullableLongLenient("updatedAtEpochMs") ?: now
                ).normalized()
            } catch (_: Exception) {
                null
            }
        }
    }
}

/**
 * 纯 org.json 编解码器（零第三方依赖）。
 */
object TodoJsonCodec {
    const val SCHEMA_VERSION = 1
    const val MODULE_ID = "com.nsj.workcalendar.guard.todo"

    fun serializeList(
        items: List<TodoMemoItem>,
        exportedAtEpochMs: Long = System.currentTimeMillis(),
        prettyIndent: Int = 2
    ): String {
        val root = JSONObject()
        root.put("schemaVersion", SCHEMA_VERSION)
        root.put("module", MODULE_ID)
        root.put("exportedAtEpochMs", exportedAtEpochMs)
        val arr = JSONArray()
        items.forEach { arr.put(it.toJson()) }
        root.put("items", arr)
        return if (prettyIndent > 0) root.toString(prettyIndent) else root.toString()
    }

    /**
     * 严格解析与校验（用于导入备份）：
     * 任何 JSON 语法错误、结构缺失、字段损坏都会抛出 IllegalArgumentException。
     */
    fun deserializeListStrict(rawJson: String): List<TodoMemoItem> {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) {
            throw IllegalArgumentException("导入内容为空")
        }
        val root = try {
            JSONObject(trimmed)
        } catch (e: JSONException) {
            throw IllegalArgumentException("JSON 格式损坏: ${e.message}", e)
        }

        if (root.has("schemaVersion") && !root.isNull("schemaVersion")) {
            val ver = try {
                root.getInt("schemaVersion")
            } catch (e: JSONException) {
                throw IllegalArgumentException("schemaVersion 字段非法", e)
            }
            if (ver < 1) {
                throw IllegalArgumentException("不支持的 schemaVersion: $ver")
            }
        }

        if (!root.has("items") || root.isNull("items")) {
            throw IllegalArgumentException("缺少 items 数组字段")
        }

        val arr = try {
            root.getJSONArray("items")
        } catch (e: JSONException) {
            throw IllegalArgumentException("items 字段不是合法数组", e)
        }

        val result = ArrayList<TodoMemoItem>(arr.length())
        val seenIds = HashSet<String>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = try {
                arr.getJSONObject(i)
            } catch (e: JSONException) {
                throw IllegalArgumentException("第 ${i + 1} 条记录不是合法 JSON 对象", e)
            }
            val item = try {
                TodoMemoItem.fromJsonStrict(obj)
            } catch (e: Exception) {
                throw IllegalArgumentException("第 ${i + 1} 条记录校验失败: ${e.message}", e)
            }
            if (!seenIds.add(item.id)) {
                throw IllegalArgumentException("存在重复的条目 id: ${item.id}")
            }
            result.add(item)
        }
        return result
    }

    /**
     * 宽容读取（用于本地文件加载，单条损坏不阻塞其余数据读取）。
     */
    fun deserializeListLenient(rawJson: String): List<TodoMemoItem> {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) return emptyList()
        return try {
            val root = JSONObject(trimmed)
            val arr = root.optJSONArray("items") ?: return emptyList()
            val result = ArrayList<TodoMemoItem>(arr.length())
            val seenIds = HashSet<String>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val item = TodoMemoItem.fromJsonLenient(obj) ?: continue
                if (seenIds.add(item.id)) {
                    result.add(item)
                }
            }
            result
        } catch (_: Exception) {
            emptyList()
        }
    }
}

private fun JSONObject.optNullableString(key: String): String? {
    if (!has(key) || isNull(key)) return null
    val raw = opt(key) ?: return null
    if (raw === JSONObject.NULL) return null
    return raw.toString()
}

private fun JSONObject.optNullableIntStrict(key: String): Int? {
    if (!has(key) || isNull(key)) return null
    return try {
        getInt(key)
    } catch (e: JSONException) {
        throw IllegalArgumentException("字段 $key 不是合法整数", e)
    }
}

private fun JSONObject.optNullableLongStrict(key: String): Long? {
    if (!has(key) || isNull(key)) return null
    return try {
        getLong(key)
    } catch (e: JSONException) {
        throw IllegalArgumentException("字段 $key 不是合法长整数", e)
    }
}

private fun JSONObject.optNullableIntLenient(key: String): Int? {
    if (!has(key) || isNull(key)) return null
    return try {
        getInt(key)
    } catch (_: Exception) {
        null
    }
}

private fun JSONObject.optNullableLongLenient(key: String): Long? {
    if (!has(key) || isNull(key)) return null
    return try {
        getLong(key)
    } catch (_: Exception) {
        null
    }
}
