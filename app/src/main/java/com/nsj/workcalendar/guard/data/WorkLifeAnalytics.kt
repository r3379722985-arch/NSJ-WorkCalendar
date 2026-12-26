package com.nsj.workcalendar.guard.data

import android.content.Context
import android.content.SharedPreferences
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import kotlin.math.max

/**
 * v2.2 纯离线职场效率计算与个人偏好存储：
 * - 下班倒计时与今日工作进度条
 * - 每月发薪日倒计时（遇休自动提前至最近工作日）
 * - 全年年假余额追踪
 * - 平日 1.5x / 休息日 2.0x / 法定假 3.0x 加班费参考估算（按当月实际工作日天数折算时薪）
 * - 6 小时/跨天闹钟与小组件自愈记录
 */
object WorkLifeAnalytics {

    private const val PREF_NAME = "nsj_work_life_prefs"
    private const val KEY_PAY_DAY = "pay_day_of_month"
    private const val KEY_ANNUAL_QUOTA = "annual_leave_quota"
    private const val KEY_MONTHLY_SALARY = "ot_monthly_salary"
    private const val KEY_HOURLY_RATE = "ot_direct_hourly_rate"
    private const val KEY_MULT_WEEKDAY = "ot_mult_weekday"
    private const val KEY_MULT_REST = "ot_mult_rest"
    private const val KEY_MULT_STATUTORY = "ot_mult_statutory"
    private const val KEY_LAST_SELF_HEAL_MS = "last_self_heal_ms"
    private const val KEY_LAST_SELF_HEAL_DATE = "last_self_heal_date"
    private const val SELF_HEAL_INTERVAL_MS = 6 * 60 * 60 * 1000L

    data class OffWorkProgress(
        val isWorkday: Boolean,
        val isDuringShift: Boolean,
        val progressPercent: Int,
        val statusText: String,
        val compactWidgetText: String
    )

    data class PaydayCountdown(
        val enabled: Boolean,
        val payDayOfMonth: Int,
        val targetDate: LocalDate?,
        val adjustedFromRest: Boolean,
        val daysRemaining: Int,
        val summaryText: String,
        val compactWidgetText: String
    )

    data class AnnualLeaveBalance(
        val totalDays: Int,
        val usedDays: Int,
        val remainingDays: Int
    )

    data class OvertimePayConfig(
        val monthlySalary: Double = 0.0,
        val directHourlyRate: Double = 0.0,
        val weekdayMultiplier: Double = 1.5,
        val restDayMultiplier: Double = 2.0,
        val statutoryMultiplier: Double = 3.0
    ) {
        /**
         * 保留兼容属性：无月份上下文时的默认时薪估算；
         * 按具体月份核算加班费时请调用 [effectiveHourlyRateForMonth]。
         */
        val effectiveHourlyRate: Double
            get() = when {
                directHourlyRate > 0.0 -> directHourlyRate
                monthlySalary > 0.0 -> monthlySalary / (21.75 * 8.0)
                else -> 0.0
            }

        /**
         * 按当月实际工作日天数折算时薪：
         * - 若手动填写了固定时薪，优先使用 directHourlyRate；
         * - 否则按「月薪 ÷ (本月工作日天数 × 8)」计算。
         */
        fun effectiveHourlyRateForMonth(monthWorkdays: Int): Double = when {
            directHourlyRate > 0.0 -> directHourlyRate
            monthlySalary > 0.0 -> if (monthWorkdays > 0) monthlySalary / (monthWorkdays * 8.0) else 0.0
            else -> 0.0
        }

        val isConfigured: Boolean
            get() = directHourlyRate > 0.0 || monthlySalary > 0.0
    }

    data class OvertimePaySummary(
        val effectiveHourlyRate: Double,
        val weekdayHours: Double,
        val restDayHours: Double,
        val statutoryHours: Double,
        val totalHours: Double,
        val estimatedPay: Double,
        val monthWorkdays: Int = 0
    )

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    // ==================== 偏好读写 ====================

    fun getPayDayOfMonth(context: Context): Int =
        prefs(context).getInt(KEY_PAY_DAY, 15).coerceIn(0, 31)

    fun setPayDayOfMonth(context: Context, day: Int) {
        prefs(context).edit().putInt(KEY_PAY_DAY, day.coerceIn(0, 31)).apply()
    }

    fun getAnnualLeaveQuota(context: Context): Int =
        prefs(context).getInt(KEY_ANNUAL_QUOTA, 5).coerceIn(0, 30)

    fun setAnnualLeaveQuota(context: Context, days: Int) {
        prefs(context).edit().putInt(KEY_ANNUAL_QUOTA, days.coerceIn(0, 30)).apply()
    }

    fun getOvertimePayConfig(context: Context): OvertimePayConfig {
        val p = prefs(context)
        return OvertimePayConfig(
            monthlySalary = p.getFloat(KEY_MONTHLY_SALARY, 0f).toDouble(),
            directHourlyRate = p.getFloat(KEY_HOURLY_RATE, 0f).toDouble(),
            weekdayMultiplier = p.getFloat(KEY_MULT_WEEKDAY, 1.5f).toDouble(),
            restDayMultiplier = p.getFloat(KEY_MULT_REST, 2.0f).toDouble(),
            statutoryMultiplier = p.getFloat(KEY_MULT_STATUTORY, 3.0f).toDouble()
        )
    }

    fun saveOvertimePayConfig(context: Context, cfg: OvertimePayConfig) {
        prefs(context).edit()
            .putFloat(KEY_MONTHLY_SALARY, cfg.monthlySalary.toFloat().coerceAtLeast(0f))
            .putFloat(KEY_HOURLY_RATE, cfg.directHourlyRate.toFloat().coerceAtLeast(0f))
            .putFloat(KEY_MULT_WEEKDAY, cfg.weekdayMultiplier.toFloat().coerceIn(0.5f, 10f))
            .putFloat(KEY_MULT_REST, cfg.restDayMultiplier.toFloat().coerceIn(0.5f, 10f))
            .putFloat(KEY_MULT_STATUTORY, cfg.statutoryMultiplier.toFloat().coerceIn(0.5f, 10f))
            .apply()
    }

    fun shouldSelfHeal(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        today: LocalDate = LocalDate.now()
    ): Boolean {
        val p = prefs(context)
        val lastMs = p.getLong(KEY_LAST_SELF_HEAL_MS, 0L)
        val lastDate = p.getString(KEY_LAST_SELF_HEAL_DATE, "")
        return lastDate != today.toString() || (nowMs - lastMs) >= SELF_HEAL_INTERVAL_MS
    }

    fun markSelfHealed(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        today: LocalDate = LocalDate.now()
    ) {
        prefs(context).edit()
            .putLong(KEY_LAST_SELF_HEAL_MS, nowMs)
            .putString(KEY_LAST_SELF_HEAL_DATE, today.toString())
            .apply()
    }

    // ==================== 纯算法计算（可单元测试） ====================

    fun computeOffWorkProgress(
        isWorkday: Boolean,
        now: LocalTime,
        shiftStart: LocalTime,
        shiftEnd: LocalTime
    ): OffWorkProgress {
        if (!isWorkday) {
            return OffWorkProgress(
                isWorkday = false,
                isDuringShift = false,
                progressPercent = 0,
                statusText = "今日休息",
                compactWidgetText = ""
            )
        }
        val startMin = shiftStart.hour * 60 + shiftStart.minute
        val endMin = shiftEnd.hour * 60 + shiftEnd.minute
        val nowMin = now.hour * 60 + now.minute

        // 跨夜班次（如 22:00 - 06:00，结束时间早于开始时间）
        if (endMin < startMin) {
            val totalMin = (24 * 60 - startMin) + endMin
            val isDuring = nowMin >= startMin || nowMin < endMin
            return if (isDuring) {
                val elapsed = if (nowMin >= startMin) {
                    nowMin - startMin
                } else {
                    (24 * 60 - startMin) + nowMin
                }
                val left = (totalMin - elapsed).coerceAtLeast(1)
                val pct = ((elapsed * 100) / totalMin).coerceIn(1, 99)
                val h = left / 60
                val m = left % 60
                val txt = if (h > 0) "距下班还剩 ${h} 小时 ${m} 分" else "距下班还剩 ${m} 分钟"
                val shortTxt = if (h > 0) "距下班 ${h}h${m}m" else "距下班 ${m}m"
                OffWorkProgress(true, true, pct, txt, shortTxt)
            } else {
                val offShiftWindow = startMin - endMin
                val minutesSinceEnd = nowMin - endMin
                val justOffWindow = minOf(60, offShiftWindow / 2)
                if (minutesSinceEnd == 0 || minutesSinceEnd < justOffWindow) {
                    OffWorkProgress(true, false, 100, "今日已到下班时间", "")
                } else {
                    val left = startMin - nowMin
                    val h = left / 60
                    val m = left % 60
                    val txt = if (h > 0) "距上班还有 ${h} 小时 ${m} 分" else "距上班还有 ${m} 分钟"
                    OffWorkProgress(true, false, 0, txt, "")
                }
            }
        }

        val totalMin = (endMin - startMin).coerceAtLeast(1)

        return when {
            nowMin < startMin -> {
                val left = startMin - nowMin
                val h = left / 60
                val m = left % 60
                val txt = if (h > 0) "距上班还有 ${h} 小时 ${m} 分" else "距上班还有 ${m} 分钟"
                OffWorkProgress(true, false, 0, txt, "")
            }

            nowMin in startMin until endMin -> {
                val elapsed = nowMin - startMin
                val left = endMin - nowMin
                val pct = ((elapsed * 100) / totalMin).coerceIn(1, 99)
                val h = left / 60
                val m = left % 60
                val txt = if (h > 0) "距下班还剩 ${h} 小时 ${m} 分" else "距下班还剩 ${m} 分钟"
                val shortTxt = if (h > 0) "距下班 ${h}h${m}m" else "距下班 ${m}m"
                OffWorkProgress(true, true, pct, txt, shortTxt)
            }

            else -> {
                OffWorkProgress(true, false, 100, "今日已到下班时间", "")
            }
        }
    }

    fun computePaydayCountdown(
        today: LocalDate,
        payDayOfMonth: Int,
        resolveDayInfo: (LocalDate) -> DayInfo
    ): PaydayCountdown {
        if (payDayOfMonth !in 1..31) {
            return PaydayCountdown(false, 0, null, false, -1, "发薪日未开启", "")
        }

        fun effectivePaydayForMonth(ym: YearMonth): Pair<LocalDate, Boolean> {
            val nominal = ym.atDay(payDayOfMonth.coerceAtMost(ym.lengthOfMonth()))
            var adjusted = nominal
            var shifted = false
            var steps = 0
            while (!resolveDayInfo(adjusted).isEffectiveWorkingDay && steps < 10) {
                adjusted = adjusted.minusDays(1)
                shifted = true
                steps++
            }
            return adjusted to shifted
        }

        val thisYm = YearMonth.from(today)
        val (thisMonthTarget, thisShifted) = effectivePaydayForMonth(thisYm)
        val (target, shifted) = if (!thisMonthTarget.isBefore(today)) {
            thisMonthTarget to thisShifted
        } else {
            effectivePaydayForMonth(thisYm.plusMonths(1))
        }

        val daysLeft = ChronoUnit.DAYS.between(today, target).toInt().coerceAtLeast(0)
        val mmdd = String.format("%02d/%02d", target.monthValue, target.dayOfMonth)
        val summary = when {
            daysLeft == 0 -> if (shifted) "今日发薪（遇休提前）" else "今日发薪日"
            shifted -> "距发薪 ${daysLeft} 天（遇休提前至 $mmdd）"
            else -> "距发薪日还有 ${daysLeft} 天"
        }
        val compact = when {
            daysLeft == 0 -> "今日发薪"
            shifted -> "发薪 ${daysLeft}天(提前$mmdd)"
            else -> "距发薪 ${daysLeft}天"
        }
        return PaydayCountdown(true, payDayOfMonth, target, shifted, daysLeft, summary, compact)
    }

    fun computeAnnualLeaveBalance(yearCalendar: YearCalendar?, totalQuota: Int): AnnualLeaveBalance {
        val safeQuota = totalQuota.coerceAtLeast(0)
        var used = 0
        yearCalendar?.overrides?.values?.forEach { ov ->
            if (ov.leaveType == LeaveType.ANNUAL) {
                used++
            }
        }
        return AnnualLeaveBalance(
            totalDays = safeQuota,
            usedDays = used,
            remainingDays = max(0, safeQuota - used)
        )
    }

    fun computeOvertimePay(
        ym: YearMonth,
        yearCalendar: YearCalendar?,
        config: OvertimePayConfig
    ): OvertimePaySummary {
        var monthWorkdays = 0
        var weekdayHrs = 0.0
        var restHrs = 0.0
        var statHrs = 0.0

        for (d in 1..ym.lengthOfMonth()) {
            val date = ym.atDay(d)
            val info = CalendarRepository.resolveDayInfo(date, yearCalendar)
            if (info.type == DayType.WORKDAY || info.type == DayType.COMPENSATORY_WORK) {
                monthWorkdays++
            }
            val ot = info.overtimeHours.toDouble()
            if (ot <= 0.0) continue
            when (info.type) {
                DayType.STATUTORY_HOLIDAY -> statHrs += ot
                DayType.REST_DAY -> restHrs += ot
                DayType.WORKDAY, DayType.COMPENSATORY_WORK -> weekdayHrs += ot
            }
        }

        val hourly = config.effectiveHourlyRateForMonth(monthWorkdays)
        val pay = hourly * (
            weekdayHrs * config.weekdayMultiplier +
                restHrs * config.restDayMultiplier +
                statHrs * config.statutoryMultiplier
            )
        return OvertimePaySummary(
            effectiveHourlyRate = hourly,
            weekdayHours = weekdayHrs,
            restDayHours = restHrs,
            statutoryHours = statHrs,
            totalHours = weekdayHrs + restHrs + statHrs,
            estimatedPay = pay,
            monthWorkdays = monthWorkdays
        )
    }

    private val overtimeRegex = Regex(
        "^(?:加班\\s*)?([+-]?(?:\\d+(?:\\.\\d+)?|\\.\\d+))\\s*(?:个?小时|时|hrs?|h)?$",
        RegexOption.IGNORE_CASE
    )

    fun parseOvertimeHours(raw: String?): Float {
        if (raw.isNullOrBlank()) return 0f
        val normalized = buildString(raw.length) {
            for (ch in raw) {
                when (ch) {
                    '\u3000', '\u00A0' -> append(' ')
                    ',', '，', '。', '．' -> append('.')
                    '－', '−' -> append('-')
                    in '\uFF01'..'\uFF5E' -> append((ch.code - 0xFEE0).toChar())
                    else -> append(ch)
                }
            }
        }.trim()

        val match = overtimeRegex.matchEntire(normalized) ?: return 0f
        val parsed = match.groupValues[1].toFloatOrNull() ?: return 0f
        return if (!parsed.isFinite() || parsed <= 0f) 0f else parsed
    }
}
