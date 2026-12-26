package com.nsj.workcalendar.guard.guard

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.core.app.NotificationCompat
import com.nsj.workcalendar.guard.R
import com.nsj.workcalendar.guard.alarm.WorkAlarmScheduler
import com.nsj.workcalendar.guard.ui.MainActivity
import java.time.LocalDate

object GuardHealth {
    fun problems(c: Context): List<String> {
        val battery = c.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(c.packageName)
        val exactOk = WorkAlarmScheduler.canScheduleExact(c) && WorkAlarmScheduler.canUseFullScreenIntent(c)
        val list = mutableListOf<String>()
        if (ClockStateStore.getTargetPackage(c).isEmpty()) list.add("目标软件")

        if (ClockStateStore.isUsageStatsMode(c)) {
            if (!UsageStatsChecker.hasUsageStatsPermission(c)) list.add("使用情况访问")
        } else {
            val am = c.getSystemService(AccessibilityManager::class.java)
            val accessibility = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                .any { it.resolveInfo?.serviceInfo?.packageName == c.packageName }
            if (!accessibility) list.add("无障碍")
            if (!Settings.canDrawOverlays(c)) list.add("悬浮窗")
        }

        if (!battery) list.add("电池优化")
        if (!exactOk) list.add("精确闹钟/全屏")
        return list
    }

    /** 每天最多提醒一次 */
    fun notifyIfBroken(c: Context) {
        val list = problems(c)
        if (list.isEmpty()) return
        val prefs = c.getSharedPreferences("guard_health", Context.MODE_PRIVATE)
        val today = LocalDate.now().toString()
        if (prefs.getString("notified", "") == today) return
        prefs.edit().putString("notified", today).apply()
        notify(c, 2201, "打卡守护未就绪", "需要处理：" + list.joinToString("、"))
    }

    fun notify(c: Context, id: Int, title: String, text: String) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("clock_guard_notice_ch", "补班与守护自检", NotificationManager.IMPORTANCE_HIGH)
        )
        val open = PendingIntent.getActivity(
            c, id,
            Intent(c, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_TAB, MainActivity.TAB_GUARD),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        nm.notify(
            id,
            NotificationCompat.Builder(c, "clock_guard_notice_ch")
                .setSmallIcon(R.drawable.ic_stat_alarm)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
        )
    }
}
