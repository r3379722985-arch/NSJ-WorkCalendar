package com.nsj.workcalendar.guard.guard

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import java.time.LocalTime

/**
 * i人事无障碍状态检测服务（v2.1 底层加固版）：
 * 1. 入口首行立即校验目标包名，绝不遍历其他应用的节点树（省电、零性能损耗）；
 * 2. 250ms 事件防抖 + 单次核验最多 2 次自动点击 + 15秒超时自动复位，杜绝死循环与切走误触发；
 * 3. 支持 08:05 / 8:05 / 08:05:12 多种时间格式，并过滤“上班时间/下班时间/班次/规定”等静态班次说明，防误判；
 * 4. 安全红线：仅在首页自动点击「考勤打卡」入口，绝不点击任何打卡按钮、绝不执行自动打卡。
 */
class ClockAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val flexibleTimeRegex = Regex("^(\\d{1,2}):(\\d{2})(?::\\d{2})?$")
    private val hhmmssRegex = Regex("^\\d{1,2}:\\d{2}:\\d{2}$")
    private val embeddedTimeRegex = Regex("(?<!\\d)(\\d{1,2}):(\\d{2})(?::\\d{2})?(?!\\d)")
    // 仅匹配“刚刚打卡成功”的瞬时确认文案；“上班已打卡/下班已打卡”交由时间轴按时段分别处理，避免下午被上午记录踢回桌面
    private val immediateSuccessKeywords = listOf("打卡成功", "打卡完成")
    private val scheduleLabelNoiseKeywords = listOf("上班时间", "下班时间", "班次", "规定", "应打卡", "排班", "打卡要求")

    private var lastEventProcessMs = 0L
    private var lastAutoClickMs = 0L
    private var autoClickCountForPending = 0
    private var lastObservedPendingStartMs = 0L
    private var attendancePageEnteredMs = 0L
    private var notifiedNotClockedInMs = 0L
    private var lastNoPunchDebugLog = ""

    private data class TextItem(
        val text: String,
        val rect: Rect,
        val node: AccessibilityNodeInfo
    )

    private data class TimelineResult(
        val morningPunch: String?,
        val eveningPunch: String?,
        val debugTimes: String
    )

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 1. 首行包名校验：非目标打卡软件直接 return，绝不遍历其他应用节点树
        val pkg = event?.packageName?.toString() ?: return
        if (!isTargetApp(pkg)) {
            if (pkg != packageName) {
                attendancePageEnteredMs = 0L
            }
            return
        }

        // 2. 250ms 防抖节流
        val nowEventMs = System.currentTimeMillis()
        if (nowEventMs - lastEventProcessMs < 250L) return
        lastEventProcessMs = nowEventMs

        val root = rootInActiveWindow ?: return
        val items = ArrayList<TextItem>()
        try {
            collectTextItems(root, items, 0)
        } catch (_: Exception) {
            return
        }
        if (items.isEmpty()) return

        val allTexts = items.map { it.text }
        val pendingPeriod = ClockStateStore.getActivePendingPeriod(this)
        val pendingStartMs = ClockStateStore.getPendingCheckStartMs(this)
        if (pendingPeriod.isNotEmpty() && pendingStartMs != lastObservedPendingStartMs) {
            lastObservedPendingStartMs = pendingStartMs
            attendancePageEnteredMs = 0L
            autoClickCountForPending = 0
        }

        val isAttendancePage = isAttendancePunchPage(allTexts)
        val isHomePage = !isAttendancePage && isIhrHomePage(allTexts)

        if (!isHomePage) {
            val successHit = allTexts.firstOrNull { text ->
                immediateSuccessKeywords.any { kw -> text.contains(kw) }
            }
            if (successHit != null) {
                markCurrentPeriodByClock(successHit)
                GuardAlarmReceiver.cancelSnooze(this)
                if (pendingPeriod.isNotEmpty()) {
                    finishAutoCheckAndGoHome("已检测到：$successHit")
                }
                return
            }
        }

        // 仅在首页且存在未超时待核验任务时，自动点击「考勤打卡」入口（单次最多点击2次）
        if (isHomePage) {
            attendancePageEnteredMs = 0L
            if (pendingPeriod.isNotEmpty() && autoClickCountForPending < 2) {
                val nowMs = System.currentTimeMillis()
                if (nowMs - lastAutoClickMs > 2500L) {
                    val entry = items.firstOrNull { it.text.trim() == "考勤打卡" }
                    if (entry != null) {
                        lastAutoClickMs = nowMs
                        autoClickCountForPending++
                        ClockStateStore.saveDebugLog(this, "在首页找到“考勤打卡”，自动点击进入...")
                        clickItem(entry)
                    }
                }
            }
            return
        }

        // 考勤打卡页：只读时间轴，绝不点击任何打卡按钮
        if (isAttendancePage) {
            val nowMs = System.currentTimeMillis()
            if (attendancePageEnteredMs == 0L) {
                attendancePageEnteredMs = nowMs
            }

            val punchResult = analyzeAttendanceTimeline(items, allTexts)
            if (punchResult.morningPunch != null && !ClockStateStore.isMorningDoneToday(this)) {
                ClockStateStore.markMorningDoneToday(this, punchResult.morningPunch)
                GuardAlarmReceiver.cancelSnooze(this)
                ClockStateStore.saveDebugLog(
                    this,
                    "已识别上班打卡：${punchResult.morningPunch} | 页面时间点：${punchResult.debugTimes}"
                )
            }
            if (punchResult.eveningPunch != null && !ClockStateStore.isEveningDoneToday(this)) {
                ClockStateStore.markEveningDoneToday(this, punchResult.eveningPunch)
                GuardAlarmReceiver.cancelSnooze(this)
                GuardAlarmReceiver.cancelOvertimeDefer(this)
                ClockStateStore.saveDebugLog(
                    this,
                    "已识别下班打卡：${punchResult.eveningPunch} | 页面时间点：${punchResult.debugTimes}"
                )
            }
            if (punchResult.morningPunch == null && punchResult.eveningPunch == null) {
                val msg = "已进入考勤打卡页，读取到时间点：${punchResult.debugTimes}（未发现打卡记录）"
                if (msg != lastNoPunchDebugLog) {
                    lastNoPunchDebugLog = msg
                    ClockStateStore.saveDebugLog(this, msg)
                }
            }

            if (pendingPeriod == "morning") {
                if (ClockStateStore.isMorningDoneToday(this)) {
                    val t = ClockStateStore.getMorningTimeText(this)
                    finishAutoCheckAndGoHome("已确认上班打卡($t)，今日不再闹钟提醒")
                } else if (nowMs - attendancePageEnteredMs >= 2600L && nowMs - notifiedNotClockedInMs > 5000L) {
                    notifiedNotClockedInMs = nowMs
                    ClockStateStore.clearPendingAutoCheck(this)
                    showToast("未检测到今日上班打卡，请手动点击打卡")
                }
            } else if (pendingPeriod == "evening") {
                if (ClockStateStore.isEveningDoneToday(this)) {
                    val t = ClockStateStore.getEveningTimeText(this)
                    finishAutoCheckAndGoHome("已确认下班打卡($t)，今日下班不再提醒")
                } else if (nowMs - attendancePageEnteredMs >= 2600L && nowMs - notifiedNotClockedInMs > 5000L) {
                    notifiedNotClockedInMs = nowMs
                    ClockStateStore.clearPendingAutoCheck(this)
                    showToast("未检测到今日下班打卡，请顺手打卡")
                }
            }
        }
    }

    private fun analyzeAttendanceTimeline(items: List<TextItem>, allTexts: List<String>): TimelineResult {
        val (shiftStartH, shiftStartM) = ClockStateStore.getShiftStart(this)
        val (shiftEndH, shiftEndM) = ClockStateStore.getShiftEnd(this)
        val shiftStartStr = ClockStateStore.formatHHmm(shiftStartH, shiftStartM)
        val shiftEndStr = ClockStateStore.formatHHmm(shiftEndH, shiftEndM)
        val shiftEndMins = shiftEndH * 60 + shiftEndM

        val density = resources.displayMetrics.density
        val minTopPx = (48f * density).toInt()
        val btnMarginPx = (16f * density).toInt()

        val punchBtn = items.firstOrNull {
            val t = it.text.trim()
            t == "打卡" || hhmmssRegex.matches(t)
        }
        val punchBtnTop = punchBtn?.rect?.top ?: Int.MAX_VALUE

        // 过滤静态班次说明文本，并标准化提取 HH:mm（支持 8:05 / 08:05 / 08:05:12）
        val timelineNodes = items.mapNotNull { item ->
            val raw = item.text.trim()
            if (scheduleLabelNoiseKeywords.any { raw.contains(it) }) return@mapNotNull null
            if (item.rect.top < minTopPx || item.rect.bottom > punchBtnTop + btnMarginPx) return@mapNotNull null
            val normalized = normalizePureTime(raw) ?: return@mapNotNull null
            if (normalized == "00:00") return@mapNotNull null
            normalized to item
        }

        val debugStr = if (timelineNodes.isEmpty()) {
            "无"
        } else {
            timelineNodes.joinToString(", ") { "${it.first}(y=${it.second.rect.top})" }
        }

        // 上班时间区间 04:00 ~ 11:30
        val morningNodes = timelineNodes.filter { (hhmm, _) ->
            toMinutes(hhmm) in 240 until 690
        }
        val shiftStartNodes = morningNodes.filter { it.first == shiftStartStr }
        var morningPunch: String? = if (shiftStartNodes.isNotEmpty()) {
            val other = morningNodes.firstOrNull { it.first != shiftStartStr }
            when {
                other != null -> other.first
                shiftStartNodes.size >= 2 -> shiftStartNodes.maxByOrNull { it.second.rect.top }?.first
                else -> null
            }
        } else if (morningNodes.size >= 2) {
            morningNodes.maxByOrNull { it.second.rect.top }?.first
        } else {
            null
        }

        if (morningPunch == null) {
            val hit = allTexts.firstOrNull { it.contains("上班已打卡") && scheduleLabelNoiseKeywords.none { k -> it.contains(k) } }
            if (hit != null) {
                morningPunch = extractFirstNormalizedTime(hit) ?: "已打卡"
            }
        }

        // 下班时间区间（班次下班前15分钟 ~ 23:59）
        val eveningMinMins = (shiftEndMins - 15).coerceAtLeast(720)
        val eveningNodes = timelineNodes.filter { (hhmm, _) ->
            toMinutes(hhmm) in eveningMinMins..1439
        }
        val shiftEndNodes = eveningNodes.filter { it.first == shiftEndStr }
        var eveningPunch: String? = if (shiftEndNodes.isNotEmpty()) {
            val other = eveningNodes.firstOrNull { it.first != shiftEndStr }
            when {
                other != null -> other.first
                shiftEndNodes.size >= 2 -> shiftEndNodes.maxByOrNull { it.second.rect.top }?.first
                else -> null
            }
        } else if (eveningNodes.size >= 2) {
            eveningNodes.maxByOrNull { it.second.rect.top }?.first
        } else {
            null
        }

        if (eveningPunch == null) {
            val hit = allTexts.firstOrNull { it.contains("下班已打卡") && scheduleLabelNoiseKeywords.none { k -> it.contains(k) } }
            if (hit != null) {
                eveningPunch = extractFirstNormalizedTime(hit) ?: "已打卡"
            }
        }

        return TimelineResult(morningPunch, eveningPunch, debugStr)
    }

    private fun normalizePureTime(raw: String): String? {
        val m = flexibleTimeRegex.matchEntire(raw) ?: return null
        val h = m.groupValues[1].toIntOrNull() ?: return null
        val min = m.groupValues[2].toIntOrNull() ?: return null
        if (h !in 0..23 || min !in 0..59) return null
        return String.format("%02d:%02d", h, min)
    }

    private fun extractFirstNormalizedTime(text: String): String? {
        val m = embeddedTimeRegex.find(text) ?: return null
        val h = m.groupValues[1].toIntOrNull() ?: return null
        val min = m.groupValues[2].toIntOrNull() ?: return null
        if (h !in 0..23 || min !in 0..59) return null
        return String.format("%02d:%02d", h, min)
    }

    private fun toMinutes(hhmm: String): Int {
        val parts = hhmm.split(":")
        if (parts.size < 2) return 0
        return (parts[0].toIntOrNull() ?: 0) * 60 + (parts[1].toIntOrNull() ?: 0)
    }

    private fun isAttendancePunchPage(texts: List<String>): Boolean {
        val hasTitle = texts.any { it.trim() == "考勤打卡" }
        val hasDetail = texts.any { t ->
            t.contains("补卡申请") ||
                t.contains("当前WIFI") ||
                t.contains("考勤范围") ||
                t.contains("查看打卡要求") ||
                hhmmssRegex.matches(t.trim())
        }
        return hasTitle && hasDetail
    }

    private fun isIhrHomePage(texts: List<String>): Boolean {
        val hasEntry = texts.any { it.trim() == "考勤打卡" }
        val hasHomeTab = texts.any {
            val t = it.trim()
            t == "我的薪资" || t == "我的消息" || t == "公告制度" || t == "首页"
        }
        return hasEntry && hasHomeTab
    }

    private fun isTargetApp(pkg: String): Boolean {
        val saved = ClockStateStore.getTargetPackage(this)
        if (saved.isNotEmpty()) return pkg == saved
        val lower = pkg.lowercase()
        return lower.contains("ihr") || lower.contains("irenshi") || lower.contains("renshi")
    }

    private fun markCurrentPeriodByClock(hitText: String) {
        val extracted = extractFirstNormalizedTime(hitText) ?: ""
        val nowHour = LocalTime.now().hour
        when {
            hitText.contains("上班") -> ClockStateStore.markMorningDoneToday(this, extracted)
            hitText.contains("下班") -> {
                GuardAlarmReceiver.cancelOvertimeDefer(this)
                ClockStateStore.markEveningDoneToday(this, extracted)
            }
            nowHour < 13 -> ClockStateStore.markMorningDoneToday(this, extracted)
            else -> {
                GuardAlarmReceiver.cancelOvertimeDefer(this)
                ClockStateStore.markEveningDoneToday(this, extracted)
            }
        }
    }

    private fun finishAutoCheckAndGoHome(message: String) {
        ClockStateStore.clearPendingAutoCheck(this)
        ClockStateStore.saveDebugLog(this, message)
        showToast(message)
        mainHandler.postDelayed({
            performGlobalAction(GLOBAL_ACTION_HOME)
        }, 550L)
    }

    private fun clickItem(item: TextItem) {
        var current: AccessibilityNodeInfo? = item.node
        while (current != null) {
            if (current.isClickable && current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return
            }
            current = current.parent
        }
        val path = Path().apply {
            moveTo(item.rect.exactCenterX(), item.rect.exactCenterY())
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 80L))
            .build()
        dispatchGesture(gesture, null, null)
    }

    private fun collectTextItems(node: AccessibilityNodeInfo?, out: MutableList<TextItem>, depth: Int) {
        if (node == null || depth > 28) return
        val rect = Rect()
        node.getBoundsInScreen(rect)
        val txt = node.text?.toString()?.trim()
        val desc = node.contentDescription?.toString()?.trim()
        if (!txt.isNullOrEmpty()) {
            out.add(TextItem(txt, rect, node))
        } else if (!desc.isNullOrEmpty()) {
            out.add(TextItem(desc, rect, node))
        }
        val count = node.childCount
        for (i in 0 until count) {
            collectTextItems(node.getChild(i), out, depth + 1)
        }
    }

    private fun showToast(msg: String) {
        mainHandler.post {
            Toast.makeText(applicationContext, msg, Toast.LENGTH_LONG).show()
        }
    }

    override fun onInterrupt() = Unit
}
