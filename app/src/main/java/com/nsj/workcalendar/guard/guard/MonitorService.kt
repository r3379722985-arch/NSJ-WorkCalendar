package com.nsj.workcalendar.guard.guard

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.nsj.workcalendar.guard.R
import com.nsj.workcalendar.guard.alarm.WorkAlarmScheduler
import com.nsj.workcalendar.guard.data.WorkLifeAnalytics
import com.nsj.workcalendar.guard.widget.WidgetUpdater
import com.nsj.workcalendar.guard.ui.MainActivity
import java.time.LocalTime

class MonitorService : Service() {

    companion object {
        private const val CHANNEL_ID = "clock_guard_monitor_ch"
        private const val NOTIF_ID = 1001

        fun ensureRunning(context: Context) {
            val intent = Intent(context, MonitorService::class.java)
            try {
                context.startForegroundService(intent)
            } catch (_: Exception) {
            }
        }
    }

    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_USER_PRESENT -> handleUserUnlocked(context)
                Intent.ACTION_CONFIGURATION_CHANGED -> WidgetUpdater.updateAll(context)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        val notification = buildNotification()
        val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIF_ID, notification, fgType)
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_CONFIGURATION_CHANGED)
        }
        ContextCompat.registerReceiver(this, unlockReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        try {
            unregisterReceiver(unlockReceiver)
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun handleUserUnlocked(context: Context) {
        // 6小时/跨天闹钟与小组件自愈兜底，防止国产ROM后台清理后漏响
        if (WorkLifeAnalytics.shouldSelfHeal(context)) {
            WorkLifeAnalytics.markSelfHealed(context)
            WorkAlarmScheduler.rescheduleAll(context)
            GuardAlarmReceiver.scheduleAllAlarms(context)
            WidgetUpdater.updateAll(context)
        }
        if (!ClockStateStore.isUsageStatsMode(context) && !ClockStateStore.isUnlockAutoCheckEnabled(context)) return
        if (ClockStateStore.isWorkdaysOnly(context) && !ClockStateStore.isWorkdayToday(context)) return
        GuardHealth.notifyIfBroken(context)
        if (ClockStateStore.isUsageStatsMode(context)) {
            UsageStatsChecker.syncTodayStatus(context, saveLog = true)
            return
        }
        if (!ClockStateStore.canRunUnlockCheck(context)) return
        if (!isAccessibilityServiceEnabled(context)) return

        val now = LocalTime.now()
        val (msH, msM) = ClockStateStore.getMorningDetectStart(context)
        val (meH, meM) = ClockStateStore.getMorningDetectEnd(context)
        val morningWinStart = LocalTime.of(msH, msM)
        val morningWinEnd = LocalTime.of(meH, meM)

        val (esH, esM) = ClockStateStore.getEveningDetectStart(context)
        val (eeH, eeM) = ClockStateStore.getEveningDetectEnd(context)
        val eveningWinStart = LocalTime.of(esH, esM)
        val eveningWinEnd = LocalTime.of(eeH, eeM)

        val overtimeUntil = ClockStateStore.getOvertimeDeferUntil(context)
        val periodToCheck = when {
            isTimeInWindow(now, morningWinStart, morningWinEnd) && !ClockStateStore.isMorningDoneToday(context) -> "morning"
            ClockStateStore.isEveningEnabled(context) &&
                System.currentTimeMillis() >= overtimeUntil &&
                isTimeInWindow(now, eveningWinStart, eveningWinEnd) &&
                !ClockStateStore.isEveningDoneToday(context) -> "evening"
            else -> return
        }

        val targetPkg = ClockStateStore.getTargetPackage(context)
        if (targetPkg.isEmpty()) return

        if (!Settings.canDrawOverlays(context)) {
            ClockStateStore.saveDebugLog(context, "未开启悬浮窗/后台弹窗权限，跳过解锁自动打开 i人事")
            return
        }

        val launchIntent = context.packageManager.getLaunchIntentForPackage(targetPkg) ?: return
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(launchIntent)
            ClockStateStore.recordUnlockCheckTime(context)
            ClockStateStore.startPendingAutoCheck(context, periodToCheck)
            ClockStateStore.saveDebugLog(context, "解锁触发自动核验($periodToCheck)，正在打开 i人事...")
        } catch (e: Exception) {
            ClockStateStore.saveDebugLog(context, "自动打开 i人事 失败：${e.message}")
        }
    }

    private fun isTimeInWindow(now: LocalTime, start: LocalTime, end: LocalTime): Boolean =
        if (!start.isAfter(end)) {
            !now.isBefore(start) && !now.isAfter(end)
        } else {
            !now.isBefore(start) || !now.isAfter(end)
        }

    private fun isAccessibilityServiceEnabled(context: Context): Boolean = try {
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val enabled = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        enabled.any { it.resolveInfo?.serviceInfo?.packageName == context.packageName }
    } catch (_: Exception) {
        false
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "打卡守护后台服务",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "保持解锁检测与打卡监控在后台稳定运行"
        }
        nm.createNotificationChannel(channel)

        val openMain = PendingIntent.getActivity(
            this,
            1001,
            Intent(this, MainActivity::class.java).apply {
                putExtra(MainActivity.EXTRA_OPEN_TAB, MainActivity.TAB_GUARD)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_alarm)
            .setContentTitle("NSJ工作历守护运行中")
            .setContentText("检测时段内打开 i人事 自动标记已打卡，未打将强力提醒")
            .setContentIntent(openMain)
            .setOngoing(true)
            .build()
    }
}
