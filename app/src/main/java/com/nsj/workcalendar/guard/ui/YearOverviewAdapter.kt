package com.nsj.workcalendar.guard.ui

import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.nsj.workcalendar.guard.R
import com.nsj.workcalendar.guard.data.CalendarRepository
import com.nsj.workcalendar.guard.data.DayType
import com.nsj.workcalendar.guard.data.LeaveType
import com.nsj.workcalendar.guard.data.YearCalendar
import java.time.LocalDate
import java.time.YearMonth

class YearOverviewAdapter(
    private val year: Int,
    private val yearCalendar: YearCalendar?,
    private val onMonthClick: (YearMonth) -> Unit
) : RecyclerView.Adapter<YearOverviewAdapter.MonthVH>() {

    private val today = LocalDate.now()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MonthVH {
        val ctx = parent.context
        val dp = ctx.resources.displayMetrics.density
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_widget_inner)
            val p = (8 * dp).toInt()
            setPadding(p, p, p, p)
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                val m = (4 * dp).toInt()
                setMargins(m, m, m, m)
            }
        }
        return MonthVH(card)
    }

    override fun onBindViewHolder(holder: MonthVH, position: Int) {
        holder.bind(YearMonth.of(year, position + 1))
    }

    override fun getItemCount(): Int = 12

    inner class MonthVH(private val card: LinearLayout) : RecyclerView.ViewHolder(card) {
        fun bind(ym: YearMonth) {
            card.removeAllViews()
            val ctx = card.context
            val dp = ctx.resources.displayMetrics.density

            // 月份标题
            val header = TextView(ctx).apply {
                text = "${ym.monthValue}月"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTypeface(null, Typeface.BOLD)
                setTextColor(
                    ContextCompat.getColor(
                        ctx,
                        if (ym.year == today.year && ym.monthValue == today.monthValue) R.color.brand_primary else R.color.text_primary
                    )
                )
                setPadding(0, 0, 0, (4 * dp).toInt())
            }
            card.addView(header)

            // 星期首行
            val weekRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            listOf("日", "一", "二", "三", "四", "五", "六").forEachIndexed { idx, w ->
                weekRow.addView(TextView(ctx).apply {
                    text = w
                    gravity = Gravity.CENTER
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f)
                    setTextColor(
                        ContextCompat.getColor(
                            ctx,
                            when (idx) {
                                0 -> R.color.brand_rose
                                6 -> R.color.brand_emerald
                                else -> R.color.text_muted
                            }
                        )
                    )
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
            }
            card.addView(weekRow)

            // 日期行（最多 6 行）
            val offset = ym.atDay(1).dayOfWeek.value % 7
            val days = ym.lengthOfMonth()
            val totalCells = ((offset + days + 6) / 7) * 7
            var row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            for (i in 0 until totalCells) {
                if (i % 7 == 0) {
                    row = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(0, (1.5f * dp).toInt(), 0, (1.5f * dp).toInt())
                    }
                    card.addView(row)
                }
                val dayNum = i - offset + 1
                val cell = TextView(ctx).apply {
                    gravity = Gravity.CENTER
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
                    fontFeatureSettings = "tnum"
                    layoutParams = LinearLayout.LayoutParams(0, (18 * dp).toInt(), 1f)
                }
                if (dayNum in 1..days) {
                    val date = ym.atDay(dayNum)
                    val info = CalendarRepository.resolveDayInfo(date, yearCalendar)
                    cell.text = dayNum.toString()
                    when {
                        date == today -> {
                            cell.setBackgroundResource(R.drawable.bg_day_today)
                            cell.setTextColor(ContextCompat.getColor(ctx, R.color.day_today_text))
                            cell.setTypeface(null, Typeface.BOLD)
                        }

                        info.leaveType != LeaveType.NONE -> {
                            cell.setBackgroundResource(R.drawable.bg_badge_paid)
                            cell.setTextColor(ContextCompat.getColor(ctx, R.color.day_paid_text))
                        }

                        info.type == DayType.STATUTORY_HOLIDAY -> {
                            cell.setBackgroundResource(R.drawable.bg_badge_stat)
                            cell.setTextColor(ContextCompat.getColor(ctx, R.color.day_statutory_text))
                            cell.setTypeface(null, Typeface.BOLD)
                        }

                        info.type == DayType.COMPENSATORY_WORK -> {
                            cell.setBackgroundResource(R.drawable.bg_badge_comp)
                            cell.setTextColor(ContextCompat.getColor(ctx, R.color.day_comp_text))
                            cell.setTypeface(null, Typeface.BOLD)
                        }

                        info.type == DayType.REST_DAY -> {
                            cell.setTextColor(ContextCompat.getColor(ctx, R.color.day_rest_text))
                        }

                        else -> {
                            cell.setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
                        }
                    }
                }
                row.addView(cell)
            }

            card.setOnClickListener { onMonthClick(ym) }
        }
    }
}
