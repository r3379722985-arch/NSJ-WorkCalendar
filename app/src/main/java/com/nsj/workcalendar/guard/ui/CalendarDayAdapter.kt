package com.nsj.workcalendar.guard.ui

import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.nsj.workcalendar.guard.R
import com.nsj.workcalendar.guard.data.DayInfo
import com.nsj.workcalendar.guard.data.DayType
import com.nsj.workcalendar.guard.data.LeaveType
import com.nsj.workcalendar.guard.data.LunarCalendar
import com.nsj.workcalendar.guard.data.PunchHistoryStore
import com.nsj.workcalendar.guard.databinding.ItemCalendarDayBinding
import java.time.LocalDate

class CalendarDayAdapter(
    private val onDayClick: (DayInfo) -> Unit,
    private val onDayLongClick: ((DayInfo) -> Unit)? = null
) : RecyclerView.Adapter<CalendarDayAdapter.DayVH>() {

    private var items: List<DayInfo?> = emptyList()
    private var punchHistory: Map<String, PunchHistoryStore.DailyPunch> = emptyMap()
    private var selectedDate: LocalDate = LocalDate.now()
    private var today: LocalDate = LocalDate.now()
    private var todoDates: Set<LocalDate> = emptySet()

    fun updateTodoDates(dates: Set<LocalDate>) {
        if (todoDates == dates) return
        todoDates = dates
        notifyDataSetChanged()
    }

    fun submit(
        newItems: List<DayInfo?>,
        selected: LocalDate,
        history: Map<String, PunchHistoryStore.DailyPunch>
    ) {
        today = LocalDate.now()
        items = newItems
        selectedDate = selected
        punchHistory = history
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): DayVH {
        val binding = ItemCalendarDayBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return DayVH(binding)
    }

    override fun onBindViewHolder(holder: DayVH, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class DayVH(private val b: ItemCalendarDayBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(info: DayInfo?) {
            if (info == null) {
                b.dayCellContainer.visibility = View.INVISIBLE
                b.root.setOnClickListener(null)
                b.root.setOnLongClickListener(null)
                return
            }
            b.dayCellContainer.visibility = View.VISIBLE
            val ctx = b.root.context
            val isToday = info.date == today
            val isSelected = info.date == selectedDate
            val hasLeave = info.leaveType != LeaveType.NONE

            b.tvDayNumber.text = info.date.dayOfMonth.toString()

            // 仅今日用墨蓝渐变圆角方块，选中日用浅蓝玻璃描边，其余日期保持极简透明留白
            val cellBg = when {
                isToday -> R.drawable.bg_day_today
                isSelected -> R.drawable.bg_day_selected
                else -> R.drawable.bg_day_work
            }
            b.dayCellContainer.setBackgroundResource(cellBg)

            // 日期数字颜色
            val numColor = when {
                isToday -> ContextCompat.getColor(ctx, R.color.day_today_text)
                info.type == DayType.STATUTORY_HOLIDAY -> ContextCompat.getColor(ctx, R.color.day_statutory_text)
                else -> ContextCompat.getColor(ctx, R.color.text_primary)
            }
            b.tvDayNumber.setTextColor(numColor)

            // 右上角极简迷你圆角徽章（休/法/补/年）
            val badge = info.displayBadge
            if (badge.isEmpty()) {
                b.tvDayBadge.visibility = View.GONE
            } else {
                b.tvDayBadge.visibility = View.VISIBLE
                b.tvDayBadge.text = badge
                if (isToday) {
                    b.tvDayBadge.setBackgroundResource(0)
                    b.tvDayBadge.setTextColor(ContextCompat.getColor(ctx, R.color.day_today_text))
                } else {
                    val (badgeBg, badgeTextColor) = when {
                        hasLeave ->
                            R.drawable.bg_badge_paid to ContextCompat.getColor(ctx, R.color.day_paid_text)
                        info.type == DayType.STATUTORY_HOLIDAY ->
                            R.drawable.bg_badge_stat to ContextCompat.getColor(ctx, R.color.day_statutory_text)
                        info.type == DayType.COMPENSATORY_WORK ->
                            R.drawable.bg_badge_comp to ContextCompat.getColor(ctx, R.color.day_comp_text)
                        else ->
                            R.drawable.bg_badge_rest to ContextCompat.getColor(ctx, R.color.day_rest_text)
                    }
                    b.tvDayBadge.setBackgroundResource(badgeBg)
                    b.tvDayBadge.setTextColor(badgeTextColor)
                }
            }

            // 农历 / 传统节日
            val lunar = LunarCalendar.fromSolar(info.date)
            val subText = lunar?.shortLabel().orEmpty()
            b.tvDayLunar.text = subText
            b.tvDayLunar.visibility = if (subText.isEmpty()) View.GONE else View.VISIBLE
            val lunarColor = when {
                isToday -> ContextCompat.getColor(ctx, R.color.day_today_text)
                !lunar?.festival.isNullOrEmpty() -> ContextCompat.getColor(ctx, R.color.brand_primary)
                else -> ContextCompat.getColor(ctx, R.color.text_muted)
            }
            b.tvDayLunar.setTextColor(lunarColor)

            // 底部极简双绿点（早/晚打卡）
            val punch = punchHistory[info.date.toString()]
            b.dotPunchMorning.visibility = if (punch?.hasMorning == true) View.VISIBLE else View.GONE
            b.dotPunchEvening.visibility = if (punch?.hasEvening == true) View.VISIBLE else View.GONE
            b.ivDayTodoDot.visibility = if (info.date in todoDates) View.VISIBLE else View.GONE

            b.root.setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onDayClick(info)
            }
            b.root.setOnLongClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                onDayLongClick?.invoke(info)
                onDayLongClick != null
            }
        }
    }
}
