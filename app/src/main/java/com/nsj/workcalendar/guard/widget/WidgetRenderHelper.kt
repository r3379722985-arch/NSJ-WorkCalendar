package com.nsj.workcalendar.guard.widget

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.widget.RemoteViews
import androidx.annotation.ColorRes
import androidx.core.content.ContextCompat
import com.nsj.workcalendar.guard.R
import com.nsj.workcalendar.guard.data.DayInfo
import com.nsj.workcalendar.guard.data.DayType
import com.nsj.workcalendar.guard.data.LeaveType
import com.nsj.workcalendar.guard.ui.MainActivity
import java.time.DayOfWeek
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap

object WidgetRenderHelper {

    private val dayNightColorCache = ConcurrentHashMap<Int, Pair<Int, Int>>()

    fun weekdayCn(date: LocalDate): String = when (date.dayOfWeek) {
        DayOfWeek.MONDAY -> "周一"
        DayOfWeek.TUESDAY -> "周二"
        DayOfWeek.WEDNESDAY -> "周三"
        DayOfWeek.THURSDAY -> "周四"
        DayOfWeek.FRIDAY -> "周五"
        DayOfWeek.SATURDAY -> "周六"
        DayOfWeek.SUNDAY -> "周日"
        null -> ""
    }

    /**
     * 应用用户自定义的小组件背景透明度（0%–100%）。
     * 底层 ImageView 使用 Day/Night 语义色 drawable，通过 setImageAlpha 控制透明度，
     * 任意透明度下切换深浅色模式都能瞬间跟随变色。
     */
    fun applyWidgetBackground(context: Context, rv: RemoteViews) {
        val opacityPercent = WidgetStylePrefs.getBgOpacityPercent(context)
        val fillAlpha = WidgetStylePrefs.opacityPercentToAlpha(opacityPercent)
        val borderAlpha = WidgetStylePrefs.borderAlphaForOpacity(opacityPercent)
        rv.setInt(R.id.widgetBgFill, "setImageAlpha", fillAlpha)
        rv.setInt(R.id.widgetBgBorder, "setImageAlpha", borderAlpha)
    }

    /**
     * 为小组件动态文字设置深浅色自适应颜色：
     * - API 31+ 使用 RemoteViews.setColorInt 同时写入浅色与深色 ARGB，系统切深色模式时桌面立即切换；
     * - API 26–30 回退当前配置色，并由 MonitorService 监听 ACTION_CONFIGURATION_CHANGED 刷新兜底。
     */
    fun setDayNightTextColor(
        context: Context,
        rv: RemoteViews,
        viewId: Int,
        @ColorRes colorRes: Int
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val (lightColor, nightColor) = resolveDayNightColors(context, colorRes)
            rv.setColorInt(viewId, "setTextColor", lightColor, nightColor)
        } else {
            rv.setTextColor(viewId, ContextCompat.getColor(context, colorRes))
        }
    }

    private fun resolveDayNightColors(context: Context, @ColorRes colorRes: Int): Pair<Int, Int> {
        return dayNightColorCache.getOrPut(colorRes) {
            val appCtx = context.applicationContext ?: context
            val lightCfg = Configuration(appCtx.resources.configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_NO
            }
            val nightCfg = Configuration(appCtx.resources.configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
            }
            val lightColor = ContextCompat.getColor(appCtx.createConfigurationContext(lightCfg), colorRes)
            val nightColor = ContextCompat.getColor(appCtx.createConfigurationContext(nightCfg), colorRes)
            lightColor to nightColor
        }
    }

    fun badgeStyle(context: Context, type: DayType): Pair<Int, Int> {
        val (bg, colRes) = badgeStyleRes(type)
        return bg to ContextCompat.getColor(context, colRes)
    }

    fun badgeStyleRes(type: DayType): Pair<Int, Int> = when (type) {
        DayType.STATUTORY_HOLIDAY -> R.drawable.bg_pill_rose to R.color.widget_text_statutory
        DayType.REST_DAY -> R.drawable.bg_pill_emerald to R.color.widget_text_rest
        DayType.COMPENSATORY_WORK -> R.drawable.bg_pill_amber to R.color.widget_text_comp
        DayType.WORKDAY -> R.drawable.bg_pill_primary to R.color.widget_text_brand
    }

    fun badgeStyleRes(info: DayInfo): Pair<Int, Int> =
        if (info.leaveType != LeaveType.NONE) {
            R.drawable.bg_badge_paid to R.color.day_paid_text
        } else {
            badgeStyleRes(info.type)
        }

    fun cellBg(type: DayType, isToday: Boolean): Int = when {
        isToday -> R.drawable.bg_day_today
        type == DayType.STATUTORY_HOLIDAY -> R.drawable.bg_day_statutory
        type == DayType.REST_DAY -> R.drawable.bg_day_rest
        type == DayType.COMPENSATORY_WORK -> R.drawable.bg_day_comp
        else -> R.drawable.bg_day_work
    }

    fun cellBg(info: DayInfo, isToday: Boolean): Int = when {
        isToday -> R.drawable.bg_day_today
        info.leaveType != LeaveType.NONE -> R.drawable.bg_day_paid
        else -> cellBg(info.type, false)
    }

    @ColorRes
    fun cellNumColorRes(type: DayType, isToday: Boolean): Int = when {
        isToday -> R.color.widget_text_today
        type == DayType.STATUTORY_HOLIDAY -> R.color.widget_text_statutory
        type == DayType.REST_DAY -> R.color.widget_text_rest
        type == DayType.COMPENSATORY_WORK -> R.color.widget_text_comp
        else -> R.color.widget_text_primary
    }

    @ColorRes
    fun cellNumColorRes(info: DayInfo, isToday: Boolean): Int = when {
        isToday -> R.color.widget_text_today
        info.leaveType != LeaveType.NONE -> R.color.day_paid_text
        else -> cellNumColorRes(info.type, false)
    }

    fun largeDayTag(info: DayInfo): String {
        if (info.leaveType != LeaveType.NONE) return info.leaveType.label
        val note = info.note.trim()
        return when (info.type) {
            DayType.STATUTORY_HOLIDAY -> note.take(3).ifEmpty { "法定假" }
            DayType.COMPENSATORY_WORK -> "补班"
            DayType.REST_DAY -> if (note.isNotEmpty() && note != "周末双休") note.take(2) else "休"
            DayType.WORKDAY -> ""
        }
    }

    fun openMainIntent(
        context: Context,
        requestCode: Int,
        tab: Int = MainActivity.TAB_CALENDAR,
        triggerCheck: Boolean = false
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_OPEN_TAB, tab)
            putExtra(MainActivity.EXTRA_TRIGGER_CHECK, triggerCheck)
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
