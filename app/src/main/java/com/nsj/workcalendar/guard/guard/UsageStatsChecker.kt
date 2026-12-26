package com.nsj.workcalendar.guard.guard

import android.Manifest
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 使用情况自动检测模式（主模式）：
 * 通过系统「使用情况访问权限」查询可配置的上班/下班检测窗口内是否打开过 i人事，
 * 且累计停留满 3 秒（防止手滑误点秒退），满足条件即自动标记已打卡。免无障碍、省电稳定。
 */
object UsageStatsChecker {

    private const val MIN_DWELL_MS = 3_000L
    private const val LOOKBACK_MS = 10 * 60 * 1000L

    data class UsageCheckResult(
        val openedEnough: Boolean,
        val lastOpenTimeStr: String,
        val durationSec: Long,
        val summary: String
    )

    fun hasUsageStatsPermission(context: Context): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        }
        if (mode == AppOpsManager.MODE_DEFAULT) {
            return context.checkCallingOrSelfPermission(Manifest.permission.PACKAGE_USAGE_STATS) ==
                PackageManager.PERMISSION_GRANTED
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /** 检查今天指定时段（"morning" / "evening"）是否打开过目标软件并停留达标 */
    fun checkPeriodOpenedToday(context: Context, period: String): UsageCheckResult {
        val targetPkg = ClockStateStore.getTargetPackage(context)
        if (targetPkg.isEmpty()) {
            return UsageCheckResult(false, "", 0L, "未选择目标软件 i人事")
        }
        if (!hasUsageStatsPermission(context)) {
            return UsageCheckResult(false, "", 0L, "未授予「使用情况访问权限」")
        }

        val (rawStartMs, rawEndMs) = computeWindowBoundsMs(context, period)
        val nowMs = System.currentTimeMillis()
        val resetMs = ClockStateStore.getTodayResetTimestampMs(context)
        val effectiveStartMs = maxOf(rawStartMs, resetMs)
        val effectiveEndMs = minOf(rawEndMs, nowMs)

        if (effectiveEndMs <= effectiveStartMs) {
            val winLabel = "${formatMsHHmm(rawStartMs)}~${formatMsHHmm(rawEndMs)}"
            return UsageCheckResult(false, "", 0L, "尚未进入本时段窗口（$winLabel）或刚重置状态")
        }

        val todayZeroMs = todayTimeMs(0, 0)
        val queryStartMs = maxOf(todayZeroMs, effectiveStartMs - LOOKBACK_MS)

        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val events = try {
            usm.queryEvents(queryStartMs, effectiveEndMs)
        } catch (e: Exception) {
            return UsageCheckResult(false, "", 0L, "查询系统使用记录失败：${e.message}")
        }

        var inTarget = false
        var sessionStartMs = 0L
        var totalForegroundMs = 0L
        var lastOpenInWindowMs = 0L

        fun closeSession(closeTimeMs: Long) {
            if (!inTarget) return
            val s = maxOf(sessionStartMs, effectiveStartMs)
            val e = minOf(closeTimeMs, effectiveEndMs)
            if (e > s) {
                totalForegroundMs += (e - s)
                lastOpenInWindowMs = maxOf(lastOpenInWindowMs, s)
            }
            inTarget = false
        }

        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            val pkg = event.packageName ?: continue
            val ts = event.timeStamp
            val type = event.eventType

            @Suppress("DEPRECATION")
            val isResumed = (type == UsageEvents.Event.MOVE_TO_FOREGROUND)
            @Suppress("DEPRECATION")
            val isPaused = (type == UsageEvents.Event.MOVE_TO_BACKGROUND)
            val isScreenOff = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                type == UsageEvents.Event.SCREEN_NON_INTERACTIVE

            if (pkg == targetPkg) {
                if (isResumed) {
                    if (!inTarget) {
                        inTarget = true
                        sessionStartMs = ts
                    }
                } else if (isPaused) {
                    closeSession(ts)
                }
            } else {
                if ((isResumed && pkg != "com.android.systemui") || isScreenOff) {
                    closeSession(ts)
                }
            }
        }

        if (inTarget) {
            closeSession(effectiveEndMs)
        }

        val durationSec = totalForegroundMs / 1000L
        val openTimeStr = if (lastOpenInWindowMs > 0L) formatMsHHmm(lastOpenInWindowMs) else ""
        val winStr = "${formatMsHHmm(effectiveStartMs)}~${formatMsHHmm(effectiveEndMs)}"

        return if (totalForegroundMs >= MIN_DWELL_MS) {
            val secLabel = durationSec.coerceAtLeast(3L)
            UsageCheckResult(
                openedEnough = true,
                lastOpenTimeStr = openTimeStr,
                durationSec = secLabel,
                summary = "在 $winStr 检测到打开 i人事（$openTimeStr，停留 ${secLabel} 秒）"
            )
        } else if (totalForegroundMs > 0L) {
            UsageCheckResult(
                openedEnough = false,
                lastOpenTimeStr = openTimeStr,
                durationSec = durationSec,
                summary = "在 $winStr 仅短暂打开（${durationSec} 秒，未满 3 秒）"
            )
        } else {
            UsageCheckResult(
                openedEnough = false,
                lastOpenTimeStr = "",
                durationSec = 0L,
                summary = "在 $winStr 未检测到打开 i人事"
            )
        }
    }

    /** 同步更新今日上下班状态：检测到窗口内打开 i人事满 3 秒即自动标记已打卡 */
    fun syncTodayStatus(context: Context, saveLog: Boolean = true): String {
        val parts = mutableListOf<String>()

        if (!ClockStateStore.isMorningDoneToday(context)) {
            val mRes = checkPeriodOpenedToday(context, "morning")
            if (mRes.openedEnough) {
                ClockStateStore.markMorningDoneToday(context, mRes.lastOpenTimeStr)
                GuardAlarmReceiver.cancelSnooze(context)
                parts.add("上班：已自动标记（${mRes.lastOpenTimeStr}，打开 i人事 ${mRes.durationSec} 秒）")
            } else {
                parts.add("上班：${mRes.summary}")
            }
        } else {
            parts.add("上班：已完成（${ClockStateStore.getMorningTimeText(context)}）")
        }

        if (ClockStateStore.isEveningEnabled(context)) {
            if (!ClockStateStore.isEveningDoneToday(context)) {
                val eRes = checkPeriodOpenedToday(context, "evening")
                if (eRes.openedEnough) {
                    ClockStateStore.markEveningDoneToday(context, eRes.lastOpenTimeStr)
                    GuardAlarmReceiver.cancelSnooze(context)
                    GuardAlarmReceiver.cancelOvertimeDefer(context)
                    parts.add("下班：已自动标记（${eRes.lastOpenTimeStr}，打开 i人事 ${eRes.durationSec} 秒）")
                } else {
                    parts.add("下班：${eRes.summary}")
                }
            } else {
                parts.add("下班：已完成（${ClockStateStore.getEveningTimeText(context)}）")
            }
        }

        val logText = "使用情况检测 | " + parts.joinToString("；")
        if (saveLog) {
            ClockStateStore.saveDebugLog(context, logText)
        }
        return logText
    }

    /** 纯算法辅助：将起止时间转换为当天分钟区间（可单元测试） */
    fun computeWindowMinutes(startHour: Int, startMinute: Int, endHour: Int, endMinute: Int): Pair<Int, Int> {
        val start = (startHour.coerceIn(0, 23) * 60 + startMinute.coerceIn(0, 59)).coerceIn(0, 23 * 60 + 58)
        val rawEnd = (endHour.coerceIn(0, 23) * 60 + endMinute.coerceIn(0, 59)).coerceIn(0, 23 * 60 + 59)
        val end = if (rawEnd > start) rawEnd else (start + 1).coerceAtMost(23 * 60 + 59)
        return start to end
    }

    private fun computeWindowBoundsMs(context: Context, period: String): Pair<Long, Long> {
        return if (period == "morning") {
            val (sH, sM) = ClockStateStore.getMorningDetectStart(context)
            val (eH, eM) = ClockStateStore.getMorningDetectEnd(context)
            val (winStart, winEnd) = computeWindowMinutes(sH, sM, eH, eM)
            todayMinutesMs(winStart) to todayMinutesMs(winEnd)
        } else {
            val (sH, sM) = ClockStateStore.getEveningDetectStart(context)
            val (eH, eM) = ClockStateStore.getEveningDetectEnd(context)
            val (winStart, winEnd) = computeWindowMinutes(sH, sM, eH, eM)
            val startMs = todayMinutesMs(winStart)
            var endMs = todayMinutesMs(winEnd)
            // 若用户开启了“今天加班”推后提醒，下班检测窗口自动顺延至推后时间，避免加班期间打卡误响
            val deferUntil = ClockStateStore.getOvertimeDeferUntil(context)
            if (deferUntil > endMs) {
                endMs = deferUntil
            }
            startMs to endMs
        }
    }

    private fun todayMinutesMs(totalMinutes: Int): Long {
        val clamped = totalMinutes.coerceIn(0, 23 * 60 + 59)
        return todayTimeMs(clamped / 60, clamped % 60)
    }

    private fun todayTimeMs(hour: Int, minute: Int): Long {
        return Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    private fun formatMsHHmm(ms: Long): String =
        SimpleDateFormat("HH:mm", Locale.US).format(Date(ms))
}
