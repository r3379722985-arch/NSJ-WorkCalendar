package com.nsj.workcalendar.guard.todo

import android.content.res.ColorStateList
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.nsj.workcalendar.guard.R
import com.nsj.workcalendar.guard.databinding.ItemTodoBinding
import java.time.LocalDate

/**
 * 待办与置顶便签列表适配器。
 */
class TodoListAdapter(
    private val onToggleCompleted: (TodoDisplayRow) -> Unit,
    private val onTogglePinned: (TodoDisplayRow) -> Unit,
    private val onItemClick: (TodoDisplayRow) -> Unit
) : ListAdapter<TodoListAdapter.TodoDisplayRow, TodoListAdapter.TodoViewHolder>(DIFF_CALLBACK) {

    data class TodoDisplayRow(
        val item: TodoMemoItem,
        val referenceDate: LocalDate,
        val isCompleted: Boolean,
        val overdueDays: Int,
        val nextOccurrenceDate: LocalDate?,
        val metaSummary: String
    )

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TodoViewHolder {
        val binding = ItemTodoBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return TodoViewHolder(binding)
    }

    override fun onBindViewHolder(holder: TodoViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class TodoViewHolder(
        private val binding: ItemTodoBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(row: TodoDisplayRow) {
            val ctx = binding.root.context
            val item = row.item

            // 标题与已完成划线态
            binding.tvTodoTitle.text = item.title
            binding.tvTodoTitle.paintFlags = if (row.isCompleted) {
                binding.tvTodoTitle.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
            } else {
                binding.tvTodoTitle.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
            }
            val contentAlpha = if (row.isCompleted || item.archived) 0.56f else 1.0f
            binding.tvTodoTitle.alpha = contentAlpha
            binding.tvTodoContent.alpha = contentAlpha
            binding.tvTodoMeta.alpha = contentAlpha

            // 一键勾选图标
            binding.ivTodoCheck.setImageResource(
                if (row.isCompleted) R.drawable.ic_todo_check_on else R.drawable.ic_todo_check_off
            )
            binding.ivTodoCheck.setOnClickListener { onToggleCompleted(row) }

            // 置顶图标（无日期便签默认置顶，定时待办可点击切换置顶）
            val isPinned = item.isEffectivePinned
            binding.ivTodoPin.alpha = if (isPinned) 1.0f else 0.32f
            val pinColor = ContextCompat.getColor(
                ctx,
                if (isPinned) R.color.brand_amber else R.color.text_muted
            )
            ImageViewCompat.setImageTintList(binding.ivTodoPin, ColorStateList.valueOf(pinColor))
            binding.ivTodoPin.setOnClickListener { onTogglePinned(row) }

            // 正文预览
            val cleanContent = item.content.trim()
            if (cleanContent.isNotEmpty()) {
                binding.tvTodoContent.visibility = View.VISIBLE
                binding.tvTodoContent.text = cleanContent
            } else {
                binding.tvTodoContent.visibility = View.GONE
            }

            // 3 色标胶囊
            binding.tvTodoTag.text = item.tag.label
            binding.tvTodoTag.setTextColor(item.tag.colorInt)
            val tagBg = ContextCompat.getDrawable(ctx, R.drawable.bg_todo_tag_pill)?.mutate()
            if (tagBg is GradientDrawable) {
                tagBg.setColor(item.tag.bgColorInt)
                binding.tvTodoTag.background = tagBg
            }

            // 类型/归档副角标
            when {
                item.archived -> {
                    binding.tvTodoTypeBadge.visibility = View.VISIBLE
                    binding.tvTodoTypeBadge.text = "已归档"
                }
                item.type == TodoItemType.PINNED_NOTE -> {
                    binding.tvTodoTypeBadge.visibility = View.VISIBLE
                    binding.tvTodoTypeBadge.text = "置顶便签"
                }
                item.isRecurring -> {
                    binding.tvTodoTypeBadge.visibility = View.VISIBLE
                    binding.tvTodoTypeBadge.text = "循环"
                }
                else -> {
                    binding.tvTodoTypeBadge.visibility = View.GONE
                }
            }

            // 逾期红字天数（仅一次性未完成待办展示）
            if (row.overdueDays > 0 && !row.isCompleted && !item.archived) {
                binding.tvTodoOverdue.visibility = View.VISIBLE
                binding.tvTodoOverdue.text = "逾期 ${row.overdueDays} 天"
            } else {
                binding.tvTodoOverdue.visibility = View.GONE
            }

            // 应用内强提醒闹钟只读标识（未完成、未归档且已设时间时展示，移除跳转系统闹钟交互）
            val showAlarmBadge = !item.archived &&
                !row.isCompleted &&
                item.type == TodoItemType.TIMED_TODO &&
                item.dueHour != null &&
                item.reminderLevel == ReminderLevel.STRONG_ALARM
            if (showAlarmBadge) {
                val roseColor = ContextCompat.getColor(ctx, R.color.brand_rose)
                binding.btnTodoAlarm.visibility = View.VISIBLE
                binding.btnTodoAlarm.isClickable = false
                binding.btnTodoAlarm.isFocusable = false
                binding.btnTodoAlarm.setOnClickListener(null)
                binding.btnTodoAlarm.setBackgroundResource(R.drawable.bg_todo_overdue_pill)
                binding.tvTodoAlarmText.text = "闹钟"
                binding.tvTodoAlarmText.setTextColor(roseColor)
                ImageViewCompat.setImageTintList(
                    binding.ivTodoAlarmIcon,
                    ColorStateList.valueOf(roseColor)
                )
            } else {
                binding.btnTodoAlarm.visibility = View.GONE
                binding.btnTodoAlarm.setOnClickListener(null)
            }

            // 底部元信息
            binding.tvTodoMeta.text = row.metaSummary

            // 整卡点击进入编辑
            binding.cardTodoRoot.setOnClickListener { onItemClick(row) }
        }
    }

    companion object {
        private val DIFF_CALLBACK = object : DiffUtil.ItemCallback<TodoDisplayRow>() {
            override fun areItemsTheSame(oldItem: TodoDisplayRow, newItem: TodoDisplayRow): Boolean =
                oldItem.item.id == newItem.item.id

            override fun areContentsTheSame(oldItem: TodoDisplayRow, newItem: TodoDisplayRow): Boolean =
                oldItem == newItem
        }
    }
}
