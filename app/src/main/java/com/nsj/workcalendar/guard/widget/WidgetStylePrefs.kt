package com.nsj.workcalendar.guard.widget

import android.content.Context
import kotlin.math.roundToInt

/**
 * 桌面日历小组件样式配置（纯本地持久化）
 */
object WidgetStylePrefs {
    private const val PREFS_NAME = "nsj_widget_style_prefs"
    private const val KEY_BG_OPACITY_PERCENT = "widget_bg_opacity_percent"
    const val DEFAULT_BG_OPACITY_PERCENT = 85

    fun clampOpacityPercent(percent: Int): Int = percent.coerceIn(0, 100)

    fun opacityPercentToAlpha(percent: Int): Int {
        val clamped = clampOpacityPercent(percent)
        return ((clamped * 255.0) / 100.0).roundToInt().coerceIn(0, 255)
    }

    fun borderAlphaForOpacity(percent: Int): Int {
        val clamped = clampOpacityPercent(percent)
        if (clamped == 0) return 0
        val fillAlpha = opacityPercentToAlpha(clamped)
        return (fillAlpha * 0.85f).roundToInt().coerceIn(48, 255)
    }

    fun getBgOpacityPercent(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return clampOpacityPercent(prefs.getInt(KEY_BG_OPACITY_PERCENT, DEFAULT_BG_OPACITY_PERCENT))
    }

    fun setBgOpacityPercent(context: Context, percent: Int) {
        val clamped = clampOpacityPercent(percent)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_BG_OPACITY_PERCENT, clamped)
            .apply()
    }
}
