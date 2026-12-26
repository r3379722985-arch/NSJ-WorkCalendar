package com.nsj.workcalendar.guard.data

import android.content.Context
import com.nsj.workcalendar.guard.guard.ClockStateStore
import com.nsj.workcalendar.guard.todo.TodoJsonCodec
import com.nsj.workcalendar.guard.todo.TodoMemoItem
import com.nsj.workcalendar.guard.todo.TodoMemoStore
import com.nsj.workcalendar.guard.widget.WidgetRenderHelper
import com.nsj.workcalendar.guard.widget.WidgetStylePrefs
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeParseException
import java.util.Locale

/**

纯本地 JSON 全量备份/恢复 & 月度考勤 CSV 导出（UTF-8 BOM）。

Schema v3 新增 todo_memos 字段，并严格保证向后兼容与数据安全：

所有 JSON 结构、字段类型与值域校验均在内存中完整完成后才落盘；

任何损坏或非法 JSON 立即抛出 IllegalArgumentException，绝不清空原有数据；

恢复旧版或部分备份（缺 todo_memos、guardConfig、punchHistory、calendars 或 alarms）时，

按节点存在标志（has*Node）精确按需写入，缺失节点一律保留本地已有数据不被清空或以默认值覆写。
*/
object BackupManager {

private const val BACKUP_SCHEMA_VERSION = 3
private const val KEY_TODO_MEMOS = "todo_memos"

data class BackupSnapshot(
    val calendars: Map<Int, YearCalendar>,
    val alarms: List<WorkAlarm>,
    val punchHistory: Map<String, PunchHistoryStore.DailyPunch>,
    val guardConfig: GuardConfigSnapshot,
    /**
     * null 表示备份中未包含 todo_memos 字段，恢复时保留本地现有待办数据不清空；
     * 非 null（含空列表）表示备份显式携带了待办快照，恢复时原子替换。
     */
    val todoMemos: List<TodoMemoItem>? = null,
    val hasCalendarsNode: Boolean = true,
    val hasAlarmsNode: Boolean = true,
    val hasPunchHistoryNode: Boolean = true,
    val hasGuardConfigNode: Boolean = true
)

data class GuardConfigSnapshot(
    val shiftStartHour: Int = 8,
    val shiftStartMinute: Int = 0,
    val shiftEndHour: Int = 16,
    val shiftEndMinute: Int = 30,
    val morningAlarmHour: Int = 7,
    val morningAlarmMinute: Int = 50,
    val eveningAlarmHour: Int = 16,
    val eveningAlarmMinute: Int = 40,
    val eveningEnabled: Boolean = true,
    val unlockAutoCheck: Boolean = true,
    val workdaysOnly: Boolean = true,
    val targetPackage: String = "",
    val targetLabel: String = "",
    val guardFadeIn: Boolean = true,
    val guardRingtoneUri: String = "",
    val guardRingtoneTitle: String = "",
    val detectionMode: String = ClockStateStore.MODE_USAGE_STATS,
    val morningDetectStartHour: Int = ClockStateStore.DEFAULT_MORNING_DETECT_START_HOUR,
    val morningDetectStartMinute: Int = ClockStateStore.DEFAULT_MORNING_DETECT_START_MINUTE,
    val morningDetectEndHour: Int = ClockStateStore.DEFAULT_MORNING_DETECT_END_HOUR,
    val morningDetectEndMinute: Int = ClockStateStore.DEFAULT_MORNING_DETECT_END_MINUTE,
    val eveningDetectStartHour: Int = ClockStateStore.DEFAULT_EVENING_DETECT_START_HOUR,
    val eveningDetectStartMinute: Int = ClockStateStore.DEFAULT_EVENING_DETECT_START_MINUTE,
    val eveningDetectEndHour: Int = ClockStateStore.DEFAULT_EVENING_DETECT_END_HOUR,
    val eveningDetectEndMinute: Int = ClockStateStore.DEFAULT_EVENING_DETECT_END_MINUTE,
    val payDayOfMonth: Int = 15,
    val annualLeaveQuota: Int = 5,
    val monthlySalary: Double = 0.0,
    val directHourlyRate: Double = 0.0,
    val weekdayMultiplier: Double = 1.5,
    val restDayMultiplier: Double = 2.0,
    val statutoryMultiplier: Double = 3.0,
    val widgetBgOpacity: Int = WidgetStylePrefs.DEFAULT_BG_OPACITY_PERCENT
)

/**
 * 纯函数恢复合并：仅用备份中显式包含的节点替换本地数据，缺失节点完整保留 [existing]。
 */
fun mergeSnapshotForRestore(
    existing: BackupSnapshot,
    incoming: BackupSnapshot
): BackupSnapshot {
    return BackupSnapshot(
        calendars = if (incoming.hasCalendarsNode && incoming.calendars.isNotEmpty()) {
            incoming.calendars
        } else {
            existing.calendars
        },
        alarms = if (incoming.hasAlarmsNode && incoming.alarms.isNotEmpty()) {
            incoming.alarms
        } else {
            existing.alarms
        },
        punchHistory = if (incoming.hasPunchHistoryNode) {
            incoming.punchHistory
        } else {
            existing.punchHistory
        },
        guardConfig = if (incoming.hasGuardConfigNode) {
            incoming.guardConfig
        } else {
            existing.guardConfig
        },
        todoMemos = if (incoming.todoMemos != null) {
            incoming.todoMemos
        } else {
            existing.todoMemos
        },
        hasCalendarsNode = existing.hasCalendarsNode || incoming.hasCalendarsNode,
        hasAlarmsNode = existing.hasAlarmsNode || incoming.hasAlarmsNode,
        hasPunchHistoryNode = existing.hasPunchHistoryNode || incoming.hasPunchHistoryNode,
        hasGuardConfigNode = existing.hasGuardConfigNode || incoming.hasGuardConfigNode
    )
}

fun serializeSnapshot(snapshot: BackupSnapshot): String {
    val root = JSONObject()
    root.put("schemaVersion", BACKUP_SCHEMA_VERSION)
    root.put("app", "com.nsj.workcalendar.guard")

    if (snapshot.hasCalendarsNode) {
        val calsObj = JSONObject()
        snapshot.calendars.forEach { (year, cal) ->
            val ovObj = JSONObject()
            cal.overrides.forEach { (dateKey, ov) ->
                ovObj.put(dateKey, JSONObject().apply {
                    put("type", ov.type.code)
                    put("note", ov.note)
                    if (ov.leaveType != LeaveType.NONE) put("leaveType", ov.leaveType.code)
                    if (ov.overtimeHours > 0f) put("overtimeHours", ov.overtimeHours.toDouble())
                })
            }
            calsObj.put(year.toString(), JSONObject().apply {
                put("title", cal.title)
                put("overrides", ovObj)
            })
        }
        root.put("calendars", calsObj)
    }

    if (snapshot.hasAlarmsNode) {
        val alarmsArr = JSONArray()
        snapshot.alarms.forEach { a ->
            alarmsArr.put(JSONObject().apply {
                put("id", a.id)
                put("hour", a.hour)
                put("minute", a.minute)
                put("label", a.label)
                put("enabled", a.enabled)
                put("repeatMode", a.repeatMode.code)
                put("vibrate", a.vibrate)
                put("fadeIn", a.fadeIn)
                put("ringtoneUri", a.ringtoneUri)
                put("ringtoneTitle", a.ringtoneTitle)
            })
        }
        root.put("alarms", alarmsArr)
    }

    if (snapshot.hasPunchHistoryNode) {
        val histObj = JSONObject()
        snapshot.punchHistory.forEach { (dateKey, rec) ->
            histObj.put(dateKey, JSONObject().apply {
                put("m", rec.morningTime)
                put("e", rec.eveningTime)
            })
        }
        root.put("punchHistory", histObj)
    }

    if (snapshot.hasGuardConfigNode) {
        val g = snapshot.guardConfig
        root.put("guardConfig", JSONObject().apply {
            put("shiftStartHour", g.shiftStartHour)
            put("shiftStartMinute", g.shiftStartMinute)
            put("shiftEndHour", g.shiftEndHour)
            put("shiftEndMinute", g.shiftEndMinute)
            put("morningAlarmHour", g.morningAlarmHour)
            put("morningAlarmMinute", g.morningAlarmMinute)
            put("eveningAlarmHour", g.eveningAlarmHour)
            put("eveningAlarmMinute", g.eveningAlarmMinute)
            put("eveningEnabled", g.eveningEnabled)
            put("unlockAutoCheck", g.unlockAutoCheck)
            put("workdaysOnly", g.workdaysOnly)
            put("targetPackage", g.targetPackage)
            put("targetLabel", g.targetLabel)
            put("guardFadeIn", g.guardFadeIn)
            put("guardRingtoneUri", g.guardRingtoneUri)
            put("guardRingtoneTitle", g.guardRingtoneTitle)
            put("detectionMode", g.detectionMode)
            put("morningDetectStartHour", g.morningDetectStartHour)
            put("morningDetectStartMinute", g.morningDetectStartMinute)
            put("morningDetectEndHour", g.morningDetectEndHour)
            put("morningDetectEndMinute", g.morningDetectEndMinute)
            put("eveningDetectStartHour", g.eveningDetectStartHour)
            put("eveningDetectStartMinute", g.eveningDetectStartMinute)
            put("eveningDetectEndHour", g.eveningDetectEndHour)
            put("eveningDetectEndMinute", g.eveningDetectEndMinute)
            put("payDayOfMonth", g.payDayOfMonth)
            put("annualLeaveQuota", g.annualLeaveQuota)
            put("monthlySalary", g.monthlySalary)
            put("directHourlyRate", g.directHourlyRate)
            put("weekdayMultiplier", g.weekdayMultiplier)
            put("restDayMultiplier", g.restDayMultiplier)
            put("statutoryMultiplier", g.statutoryMultiplier)
            put("widgetBgOpacity", g.widgetBgOpacity)
        })
    }

    if (snapshot.todoMemos != null) {
        val todoArr = JSONArray()
        snapshot.todoMemos.forEach { item ->
            todoArr.put(item.toJson())
        }
        root.put(KEY_TODO_MEMOS, todoArr)
    }

    return root.toString(2)
}

fun deserializeSnapshot(jsonStr: String): BackupSnapshot {
    val trimmed = jsonStr.trim()
    if (trimmed.isEmpty()) {
        throw IllegalArgumentException("备份文件内容为空")
    }
    val root = try {
        JSONObject(trimmed)
    } catch (e: JSONException) {
        throw IllegalArgumentException("备份 JSON 格式损坏: ${e.message}", e)
    }

    if (root.has("schemaVersion")) {
        val ver = root.optIntStrict("schemaVersion", -1)
        if (ver < 1) {
            throw IllegalArgumentException("schemaVersion 非法: $ver")
        }
    }

    val hasCalendars = root.has("calendars")
    val hasAlarms = root.has("alarms")
    val hasPunchHistory = root.has("punchHistory")
    val hasGuardConfig = root.has("guardConfig")
    val hasTodoMemos = root.has(KEY_TODO_MEMOS)

    if (!hasCalendars && !hasAlarms && !hasPunchHistory && !hasGuardConfig && !hasTodoMemos) {
        throw IllegalArgumentException("备份文件格式无效：缺少核心数据节点")
    }

    val calendars = LinkedHashMap<Int, YearCalendar>()
    if (hasCalendars) {
        if (root.isNull("calendars")) {
            throw IllegalArgumentException("calendars 字段不能为空值")
        }
        val calsObj = try {
            root.getJSONObject("calendars")
        } catch (e: JSONException) {
            throw IllegalArgumentException("calendars 字段格式损坏", e)
        }
        val keys = calsObj.keys()
        while (keys.hasNext()) {
            val yStr = keys.next()
            val yearInt = yStr.toIntOrNull()
                ?: throw IllegalArgumentException("calendars 包含非法年份键: $yStr")
            if (yearInt !in 1970..2100) {
                throw IllegalArgumentException("calendars 年份超出合理范围: $yearInt")
            }
            val obj = try {
                calsObj.getJSONObject(yStr)
            } catch (e: JSONException) {
                throw IllegalArgumentException("年份 $yearInt 日历对象损坏", e)
            }
            val title = obj.optStringStrict("title", "${yearInt}年工作日历")
            val overrides = LinkedHashMap<String, DayOverride>()
            if (obj.has("overrides") && !obj.isNull("overrides")) {
                val ovObj = try {
                    obj.getJSONObject("overrides")
                } catch (e: JSONException) {
                    throw IllegalArgumentException("年份 $yearInt overrides 字段损坏", e)
                }
                val dKeys = ovObj.keys()
                while (dKeys.hasNext()) {
                    val dk = dKeys.next()
                    try {
                        LocalDate.parse(dk)
                    } catch (e: DateTimeParseException) {
                        throw IllegalArgumentException("日历覆盖日期格式无效: $dk", e)
                    }
                    val item = try {
                        ovObj.getJSONObject(dk)
                    } catch (e: JSONException) {
                        throw IllegalArgumentException("日期 $dk 覆盖项损坏", e)
                    }
                    val typeCode = item.optStringStrict("type", "WORK")
                    val leaveCode = item.optStringStrict("leaveType", "NONE")
                    val otHours = item.optDoubleStrict("overtimeHours", 0.0)
                    if (otHours.isNaN() || otHours.isInfinite() || otHours < 0.0 || otHours > 24.0) {
                        throw IllegalArgumentException("日期 $dk 加班时长超出范围: $otHours")
                    }
                    overrides[dk] = DayOverride(
                        type = DayType.fromCode(typeCode),
                        note = item.optStringStrict("note", ""),
                        leaveType = LeaveType.fromCode(leaveCode),
                        overtimeHours = otHours.toFloat()
                    )
                }
            }
            calendars[yearInt] = YearCalendar(yearInt, title, overrides)
        }
    }

    val alarms = ArrayList<WorkAlarm>()
    if (hasAlarms) {
        if (root.isNull("alarms")) {
            throw IllegalArgumentException("alarms 字段不能为空值")
        }
        val arr = try {
            root.getJSONArray("alarms")
        } catch (e: JSONException) {
            throw IllegalArgumentException("alarms 字段不是合法数组", e)
        }
        for (i in 0 until arr.length()) {
            val o = try {
                arr.getJSONObject(i)
            } catch (e: JSONException) {
                throw IllegalArgumentException("第 ${i + 1} 条闹钟记录损坏", e)
            }
            val hour = o.optIntStrict("hour", 7)
            val minute = o.optIntStrict("minute", 0)
            if (hour !in 0..23 || minute !in 0..59) {
                throw IllegalArgumentException("第 ${i + 1} 条闹钟时间非法: $hour:$minute")
            }
            alarms.add(
                WorkAlarm(
                    id = o.optIntStrict("id", i + 1),
                    hour = hour,
                    minute = minute,
                    label = o.optStringStrict("label", "工作日闹钟"),
                    enabled = o.optBooleanStrict("enabled", true),
                    repeatMode = AlarmRepeatMode.fromCode(o.optStringStrict("repeatMode", "WORKDAYS")),
                    vibrate = o.optBooleanStrict("vibrate", true),
                    fadeIn = o.optBooleanStrict("fadeIn", true),
                    ringtoneUri = o.optStringStrict("ringtoneUri", ""),
                    ringtoneTitle = o.optStringStrict("ringtoneTitle", "")
                )
            )
        }
    }

    val history = LinkedHashMap<String, PunchHistoryStore.DailyPunch>()
    if (hasPunchHistory) {
        if (root.isNull("punchHistory")) {
            throw IllegalArgumentException("punchHistory 字段不能为空值")
        }
        val hObj = try {
            root.getJSONObject("punchHistory")
        } catch (e: JSONException) {
            throw IllegalArgumentException("punchHistory 字段格式损坏", e)
        }
        val keys = hObj.keys()
        while (keys.hasNext()) {
            val dk = keys.next()
            try {
                LocalDate.parse(dk)
            } catch (e: DateTimeParseException) {
                throw IllegalArgumentException("打卡历史日期格式无效: $dk", e)
            }
            val item = try {
                hObj.getJSONObject(dk)
            } catch (e: JSONException) {
                throw IllegalArgumentException("打卡记录 $dk 损坏", e)
            }
            history[dk] = PunchHistoryStore.DailyPunch(
                morningTime = item.optStringStrict("m", ""),
                eveningTime = item.optStringStrict("e", "")
            )
        }
    }

    val guardConfig = if (hasGuardConfig) {
        if (root.isNull("guardConfig")) {
            throw IllegalArgumentException("guardConfig 字段不能为空值")
        }
        val gObj = try {
            root.getJSONObject("guardConfig")
        } catch (e: JSONException) {
            throw IllegalArgumentException("guardConfig 字段格式损坏", e)
        }
        GuardConfigSnapshot(
            shiftStartHour = gObj.optIntStrict("shiftStartHour", 8).coerceIn(0, 23),
            shiftStartMinute = gObj.optIntStrict("shiftStartMinute", 0).coerceIn(0, 59),
            shiftEndHour = gObj.optIntStrict("shiftEndHour", 16).coerceIn(0, 23),
            shiftEndMinute = gObj.optIntStrict("shiftEndMinute", 30).coerceIn(0, 59),
            morningAlarmHour = gObj.optIntStrict("morningAlarmHour", 7).coerceIn(0, 23),
            morningAlarmMinute = gObj.optIntStrict("morningAlarmMinute", 50).coerceIn(0, 59),
            eveningAlarmHour = gObj.optIntStrict("eveningAlarmHour", 16).coerceIn(0, 23),
            eveningAlarmMinute = gObj.optIntStrict("eveningAlarmMinute", 40).coerceIn(0, 59),
            eveningEnabled = gObj.optBooleanStrict("eveningEnabled", true),
            unlockAutoCheck = gObj.optBooleanStrict("unlockAutoCheck", true),
            workdaysOnly = gObj.optBooleanStrict("workdaysOnly", true),
            targetPackage = gObj.optStringStrict("targetPackage", ""),
            targetLabel = gObj.optStringStrict("targetLabel", ""),
            guardFadeIn = gObj.optBooleanStrict("guardFadeIn", true),
            guardRingtoneUri = gObj.optStringStrict("guardRingtoneUri", ""),
            guardRingtoneTitle = gObj.optStringStrict("guardRingtoneTitle", ""),
            detectionMode = gObj.optStringStrict("detectionMode", ClockStateStore.MODE_USAGE_STATS),
            morningDetectStartHour = gObj.optIntStrict("morningDetectStartHour", ClockStateStore.DEFAULT_MORNING_DETECT_START_HOUR).coerceIn(0, 23),
            morningDetectStartMinute = gObj.optIntStrict("morningDetectStartMinute", ClockStateStore.DEFAULT_MORNING_DETECT_START_MINUTE).coerceIn(0, 59),
            morningDetectEndHour = gObj.optIntStrict("morningDetectEndHour", ClockStateStore.DEFAULT_MORNING_DETECT_END_HOUR).coerceIn(0, 23),
            morningDetectEndMinute = gObj.optIntStrict("morningDetectEndMinute", ClockStateStore.DEFAULT_MORNING_DETECT_END_MINUTE).coerceIn(0, 59),
            eveningDetectStartHour = gObj.optIntStrict("eveningDetectStartHour", ClockStateStore.DEFAULT_EVENING_DETECT_START_HOUR).coerceIn(0, 23),
            eveningDetectStartMinute = gObj.optIntStrict("eveningDetectStartMinute", ClockStateStore.DEFAULT_EVENING_DETECT_START_MINUTE).coerceIn(0, 59),
            eveningDetectEndHour = gObj.optIntStrict("eveningDetectEndHour", ClockStateStore.DEFAULT_EVENING_DETECT_END_HOUR).coerceIn(0, 23),
            eveningDetectEndMinute = gObj.optIntStrict("eveningDetectEndMinute", ClockStateStore.DEFAULT_EVENING_DETECT_END_MINUTE).coerceIn(0, 59),
            payDayOfMonth = gObj.optIntStrict("payDayOfMonth", 15).coerceIn(0, 31),
            annualLeaveQuota = gObj.optIntStrict("annualLeaveQuota", 5).coerceIn(0, 30),
            monthlySalary = gObj.optDoubleStrict("monthlySalary", 0.0).coerceAtLeast(0.0),
            directHourlyRate = gObj.optDoubleStrict("directHourlyRate", 0.0).coerceAtLeast(0.0),
            weekdayMultiplier = gObj.optDoubleStrict("weekdayMultiplier", 1.5).coerceIn(0.5, 10.0),
            restDayMultiplier = gObj.optDoubleStrict("restDayMultiplier", 2.0).coerceIn(0.5, 10.0),
            statutoryMultiplier = gObj.optDoubleStrict("statutoryMultiplier", 3.0).coerceIn(0.5, 10.0),
            widgetBgOpacity = gObj.optIntStrict("widgetBgOpacity", WidgetStylePrefs.DEFAULT_BG_OPACITY_PERCENT).coerceIn(0, 100)
        )
    } else {
        GuardConfigSnapshot()
    }

    val todoMemos: List<TodoMemoItem>? = if (hasTodoMemos) {
        if (root.isNull(KEY_TODO_MEMOS)) {
            throw IllegalArgumentException("todo_memos 字段不能为空值")
        }
        val todoArr = try {
            root.getJSONArray(KEY_TODO_MEMOS)
        } catch (e: JSONException) {
            throw IllegalArgumentException("todo_memos 字段不是合法数组", e)
        }
        val parsedTodos = ArrayList<TodoMemoItem>(todoArr.length())
        val seenIds = HashSet<String>(todoArr.length())
        for (i in 0 until todoArr.length()) {
            val obj = try {
                todoArr.getJSONObject(i)
            } catch (e: JSONException) {
                throw IllegalArgumentException("todo_memos 第 ${i + 1} 条记录不是合法对象", e)
            }
            val item = try {
                TodoMemoItem.fromJsonStrict(obj)
            } catch (e: Exception) {
                throw IllegalArgumentException("todo_memos 第 ${i + 1} 条记录校验失败: ${e.message}", e)
            }
            if (!seenIds.add(item.id)) {
                throw IllegalArgumentException("todo_memos 存在重复条目 id: ${item.id}")
            }
            parsedTodos.add(item)
        }
        parsedTodos
    } else {
        null
    }

    return BackupSnapshot(
        calendars = calendars,
        alarms = alarms,
        punchHistory = history,
        guardConfig = guardConfig,
        todoMemos = todoMemos,
        hasCalendarsNode = hasCalendars,
        hasAlarmsNode = hasAlarms,
        hasPunchHistoryNode = hasPunchHistory,
        hasGuardConfigNode = hasGuardConfig
    )
}

fun exportFullBackupJson(context: Context): String {
    val repo = CalendarRepository(context)
    val (ssH, ssM) = ClockStateStore.getShiftStart(context)
    val (seH, seM) = ClockStateStore.getShiftEnd(context)
    val (maH, maM) = ClockStateStore.getMorningAlarm(context)
    val (eaH, eaM) = ClockStateStore.getEveningAlarm(context)
    val (mdsH, mdsM) = ClockStateStore.getMorningDetectStart(context)
    val (mdeH, mdeM) = ClockStateStore.getMorningDetectEnd(context)
    val (edsH, edsM) = ClockStateStore.getEveningDetectStart(context)
    val (edeH, edeM) = ClockStateStore.getEveningDetectEnd(context)
    val otCfg = WorkLifeAnalytics.getOvertimePayConfig(context)
    val todos = TodoMemoStore.getInstance(context).getAll(includeArchived = true)

    val snapshot = BackupSnapshot(
        calendars = repo.getAllCalendars(),
        alarms = repo.getAlarms(),
        punchHistory = PunchHistoryStore.getAll(context),
        guardConfig = GuardConfigSnapshot(
            shiftStartHour = ssH,
            shiftStartMinute = ssM,
            shiftEndHour = seH,
            shiftEndMinute = seM,
            morningAlarmHour = maH,
            morningAlarmMinute = maM,
            eveningAlarmHour = eaH,
            eveningAlarmMinute = eaM,
            eveningEnabled = ClockStateStore.isEveningEnabled(context),
            unlockAutoCheck = ClockStateStore.isUnlockAutoCheckEnabled(context),
            workdaysOnly = ClockStateStore.isWorkdaysOnly(context),
            targetPackage = ClockStateStore.getTargetPackage(context),
            targetLabel = ClockStateStore.getTargetLabel(context),
            guardFadeIn = ClockStateStore.isGuardFadeInEnabled(context),
            guardRingtoneUri = ClockStateStore.getGuardRingtoneUri(context),
            guardRingtoneTitle = ClockStateStore.getGuardRingtoneTitle(context),
            detectionMode = ClockStateStore.getDetectionMode(context),
            morningDetectStartHour = mdsH,
            morningDetectStartMinute = mdsM,
            morningDetectEndHour = mdeH,
            morningDetectEndMinute = mdeM,
            eveningDetectStartHour = edsH,
            eveningDetectStartMinute = edsM,
            eveningDetectEndHour = edeH,
            eveningDetectEndMinute = edeM,
            payDayOfMonth = WorkLifeAnalytics.getPayDayOfMonth(context),
            annualLeaveQuota = WorkLifeAnalytics.getAnnualLeaveQuota(context),
            monthlySalary = otCfg.monthlySalary,
            directHourlyRate = otCfg.directHourlyRate,
            weekdayMultiplier = otCfg.weekdayMultiplier,
            restDayMultiplier = otCfg.restDayMultiplier,
            statutoryMultiplier = otCfg.statutoryMultiplier,
            widgetBgOpacity = WidgetStylePrefs.getBgOpacityPercent(context)
        ),
        todoMemos = todos
    )
    return serializeSnapshot(snapshot)
}

fun importFullBackupJson(context: Context, jsonStr: String): String {
    // 严格全量内存解析与二次预检；任何损坏或类型错误都在此处抛异常，绝不修改本地数据
    val snap = deserializeSnapshot(jsonStr)
    val todoPayloadForStore = snap.todoMemos?.let { list ->
        TodoJsonCodec.serializeList(list, prettyIndent = 0).also { serialized ->
            TodoJsonCodec.deserializeListStrict(serialized)
        }
    }

    val repo = CalendarRepository(context)
    if (snap.hasCalendarsNode && snap.calendars.isNotEmpty()) {
        repo.replaceAllCalendars(snap.calendars)
        TodoMemoStore.getInstance(context).invalidateWorkdayCache()
    }
    if (snap.hasAlarmsNode && snap.alarms.isNotEmpty()) {
        repo.saveAlarms(snap.alarms)
    }
    if (snap.hasPunchHistoryNode) {
        PunchHistoryStore.replaceAll(context, snap.punchHistory)
        ClockStateStore.syncTodayFromHistory(context)
    }
    if (snap.hasGuardConfigNode) {
        val g = snap.guardConfig
        ClockStateStore.setShiftStart(context, g.shiftStartHour, g.shiftStartMinute)
        ClockStateStore.setShiftEnd(context, g.shiftEndHour, g.shiftEndMinute)
        ClockStateStore.setMorningAlarm(context, g.morningAlarmHour, g.morningAlarmMinute)
        ClockStateStore.setEveningAlarm(context, g.eveningAlarmHour, g.eveningAlarmMinute)
        ClockStateStore.setEveningEnabled(context, g.eveningEnabled)
        ClockStateStore.setUnlockAutoCheckEnabled(context, g.unlockAutoCheck)
        ClockStateStore.setWorkdaysOnly(context, g.workdaysOnly)
        ClockStateStore.setGuardFadeInEnabled(context, g.guardFadeIn)
        ClockStateStore.setGuardRingtone(context, g.guardRingtoneUri, g.guardRingtoneTitle)
        ClockStateStore.setDetectionMode(context, g.detectionMode)
        ClockStateStore.setMorningDetectStart(context, g.morningDetectStartHour, g.morningDetectStartMinute)
        ClockStateStore.setMorningDetectEnd(context, g.morningDetectEndHour, g.morningDetectEndMinute)
        ClockStateStore.setEveningDetectStart(context, g.eveningDetectStartHour, g.eveningDetectStartMinute)
        ClockStateStore.setEveningDetectEnd(context, g.eveningDetectEndHour, g.eveningDetectEndMinute)
        WorkLifeAnalytics.setPayDayOfMonth(context, g.payDayOfMonth)
        WorkLifeAnalytics.setAnnualLeaveQuota(context, g.annualLeaveQuota)
        WorkLifeAnalytics.saveOvertimePayConfig(
            context,
            WorkLifeAnalytics.OvertimePayConfig(
                monthlySalary = g.monthlySalary,
                directHourlyRate = g.directHourlyRate,
                weekdayMultiplier = g.weekdayMultiplier,
                restDayMultiplier = g.restDayMultiplier,
                statutoryMultiplier = g.statutoryMultiplier
            )
        )
        WidgetStylePrefs.setBgOpacityPercent(context, g.widgetBgOpacity)
        if (g.targetPackage.isNotBlank()) {
            ClockStateStore.setTargetApp(context, g.targetPackage, g.targetLabel)
        }
    }
    if (todoPayloadForStore != null) {
        TodoMemoStore.getInstance(context).importJsonOrThrow(
            rawJson = todoPayloadForStore,
            replaceExisting = true
        )
    }

    val parts = ArrayList<String>(5)
    if (snap.hasCalendarsNode) parts.add("${snap.calendars.size} 个年份日历")
    if (snap.hasAlarmsNode) parts.add("${snap.alarms.size} 个闹钟")
    if (snap.hasPunchHistoryNode) parts.add("${snap.punchHistory.size} 天打卡记录")
    if (snap.hasGuardConfigNode) parts.add("打卡守护配置")
    if (snap.todoMemos != null) parts.add("${snap.todoMemos.size} 条待办备忘")

    val baseMsg = "已恢复 ${parts.joinToString("、")}"
    return if (snap.todoMemos == null) "$baseMsg（旧版备份，原有待办已保留）" else baseMsg
}

fun exportMonthCsv(context: Context, ym: YearMonth): String {
    val repo = CalendarRepository(context)
    val cal = repo.getYearCalendar(ym.year)
    val history = PunchHistoryStore.getAll(context)
    return buildMonthCsv(ym, cal, history)
}

fun buildMonthCsv(
    ym: YearMonth,
    yearCalendar: YearCalendar?,
    history: Map<String, PunchHistoryStore.DailyPunch>
): String {
    val sb = StringBuilder()
    sb.append('\uFEFF') // UTF-8 BOM for Excel
    sb.append("日期,星期,农历,班休类型,上班打卡,下班打卡,在岗时长(小时),请假类型,加班(小时),备注\n")
    for (d in 1..ym.lengthOfMonth()) {
        val date = ym.atDay(d)
        val info = CalendarRepository.resolveDayInfo(date, yearCalendar)
        val lunar = LunarCalendar.fromSolar(date)?.shortLabel().orEmpty()
        val punch = history[date.toString()] ?: PunchHistoryStore.DailyPunch()
        val hoursStr = punch.workHoursOrNull()?.let { String.format(Locale.US, "%.2f", it) } ?: ""
        val leaveStr = if (info.leaveType != LeaveType.NONE) info.leaveType.label else ""
        val otStr = if (info.overtimeHours > 0f) String.format(Locale.US, "%.1f", info.overtimeHours) else ""
        val row = listOf(
            date.toString(),
            WidgetRenderHelper.weekdayCn(date),
            lunar,
            info.type.label,
            punch.morningTime,
            punch.eveningTime,
            hoursStr,
            leaveStr,
            otStr,
            info.note
        ).joinToString(",") { csvEscape(it) }
        sb.append(row).append("\n")
    }
    return sb.toString()
}

private fun csvEscape(value: String): String {
    return if (value.contains(',') || value.contains('"') || value.contains('\n')) {
        "\"" + value.replace("\"", "\"\"") + "\""
    } else {
        value
    }
}

private fun JSONObject.optIntStrict(key: String, defaultValue: Int): Int {
    if (!has(key)) return defaultValue
    if (isNull(key)) throw IllegalArgumentException("字段 $key 不能为空值")
    val raw = opt(key)
    if (raw is Boolean || raw !is Number) {
        throw IllegalArgumentException("字段 $key 不是合法整数")
    }
    val d = raw.toDouble()
    if (d.isNaN() || d.isInfinite() || d % 1.0 != 0.0) {
        throw IllegalArgumentException("字段 $key 不是合法整数: $raw")
    }
    return raw.toInt()
}

private fun JSONObject.optDoubleStrict(key: String, defaultValue: Double): Double {
    if (!has(key)) return defaultValue
    if (isNull(key)) throw IllegalArgumentException("字段 $key 不能为空值")
    val raw = opt(key)
    if (raw is Boolean || raw !is Number) {
        throw IllegalArgumentException("字段 $key 不是合法数字")
    }
    val d = raw.toDouble()
    if (d.isNaN() || d.isInfinite()) {
        throw IllegalArgumentException("字段 $key 数字无效")
    }
    return d
}

private fun JSONObject.optBooleanStrict(key: String, defaultValue: Boolean): Boolean {
    if (!has(key)) return defaultValue
    if (isNull(key)) throw IllegalArgumentException("字段 $key 不能为空值")
    val raw = opt(key)
    if (raw !is Boolean) {
        throw IllegalArgumentException("字段 $key 不是合法布尔值")
    }
    return raw
}

private fun JSONObject.optStringStrict(key: String, defaultValue: String): String {
    if (!has(key)) return defaultValue
    if (isNull(key)) throw IllegalArgumentException("字段 $key 不能为空值")
    val raw = opt(key)
    if (raw !is String) {
        throw IllegalArgumentException("字段 $key 不是合法字符串")
    }
    return raw
}


}
