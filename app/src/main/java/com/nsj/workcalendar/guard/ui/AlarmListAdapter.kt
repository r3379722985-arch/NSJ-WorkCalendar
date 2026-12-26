package com.nsj.workcalendar.guard.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.nsj.workcalendar.guard.data.WorkAlarm
import com.nsj.workcalendar.guard.databinding.ItemAlarmBinding

class AlarmListAdapter(
    private val onToggle: (WorkAlarm, Boolean) -> Unit,
    private val onEdit: (WorkAlarm) -> Unit,
    private val onDelete: (WorkAlarm) -> Unit
) : RecyclerView.Adapter<AlarmListAdapter.AlarmVH>() {

    private var alarms: List<WorkAlarm> = emptyList()

    fun submit(list: List<WorkAlarm>) {
        alarms = list
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AlarmVH {
        val b = ItemAlarmBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return AlarmVH(b)
    }

    override fun onBindViewHolder(holder: AlarmVH, position: Int) {
        holder.bind(alarms[position])
    }

    override fun getItemCount(): Int = alarms.size

    inner class AlarmVH(private val b: ItemAlarmBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(alarm: WorkAlarm) {
            b.tvAlarmTime.text = alarm.formatTime()
            b.tvAlarmLabel.text = alarm.label
            b.tvAlarmRepeat.text = alarm.repeatMode.label
            b.swAlarmEnabled.setOnCheckedChangeListener(null)
            b.swAlarmEnabled.isChecked = alarm.enabled
            b.swAlarmEnabled.setOnCheckedChangeListener { _, isChecked ->
                onToggle(alarm, isChecked)
            }
            b.btnEditAlarm.setOnClickListener { onEdit(alarm) }
            b.btnDeleteAlarm.setOnClickListener { onDelete(alarm) }
        }
    }
}
