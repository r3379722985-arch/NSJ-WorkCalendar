package com.nsj.workcalendar.guard.todo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.datepicker.MaterialDatePicker
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.nsj.workcalendar.guard.R
import com.nsj.workcalendar.guard.data.CalendarRepository
import com.nsj.workcalendar.guard.databinding.DialogTimePickerBinding
import com.nsj.workcalendar.guard.databinding.DialogTodoEditBinding
import com.nsj.workcalendar.guard.databinding.LayoutModernSheetBinding
import com.nsj.workcalendar.guard.databinding.ViewTodoTabBinding
import com.nsj.workcalendar.guard.ui.ModernOptionPicker
import com.nsj.workcalendar.guard.widget.WidgetUpdater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import java.util.UUID

/**
 * 主界面「待办与备忘」统一入口控制器（纯离线）。
 *
 * 负责搜索过滤、标签筛选、模式切换、现代圆角弹窗编辑、按循环规则智能联动日期/时间、
 * 跨天自动刷新、桌面小组件联动以及应用内待办闹钟 [TodoAlarmScheduler.rescheduleAll] 同步。
 */
class TodoTabController(
    private val activity: AppCompatActivity,
    private val binding: ViewTodoTabBinding,
    private val calendarRepo: CalendarRepository
) {

    enum class ViewMode { ALL, TODO_ONLY, NOTE_ONLY, ARCHIVED }

    private val store: TodoMemoStore = TodoMemoStore.getInstance(activity.applicationContext)
    private var viewMode: ViewMode = ViewMode.ALL
    private var selectedTagFilter: TodoTag? = null
    private var searchQuery: String = ""
    private var lastRenderedDate: LocalDate = LocalDate.now()
    private var receiversRegistered: Boolean = false

    @Volatile
    private var pendingSyncDay: Boolean = false

    private val coalescedRefreshRunnable = Runnable {
        if (!activity.isFinishing && !activity.isDestroyed) {
            val needSync = pendingSyncDay
            pendingSyncDay = false
            refresh(syncDay = needSync)
        }
    }

    private val adapter = TodoListAdapter(
        onToggleCompleted = { row -> handleToggleCompleted(row) },
        onTogglePinned = { row -> handleTogglePinned(row) },
        onItemClick = { row -> showEditDialog(row.item) }
    )

    private val storeListener: () -> Unit = {
        scheduleCoalescedRefresh(syncDay = false)
    }

    private val widgetChangeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == TodoWidgetActionReceiver.ACTION_TODO_DATA_CHANGED) {
                scheduleCoalescedRefresh(syncDay = false)
            }
        }
    }

    private val dateChangeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            if (action == Intent.ACTION_DATE_CHANGED ||
                action == Intent.ACTION_TIME_CHANGED ||
                action == Intent.ACTION_TIMEZONE_CHANGED
            ) {
                scheduleCoalescedRefresh(syncDay = true)
            }
        }
    }

    init {
        setupViews()
        refresh(syncDay = true)
    }

    fun registerReceivers() {
        if (receiversRegistered) return
        store.addChangeListener(storeListener)
        ContextCompat.registerReceiver(
            activity,
            widgetChangeReceiver,
            IntentFilter(TodoWidgetActionReceiver.ACTION_TODO_DATA_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        ContextCompat.registerReceiver(
            activity,
            dateChangeReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_DATE_CHANGED)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        receiversRegistered = true
    }

    fun unregisterReceivers() {
        binding.root.removeCallbacks(coalescedRefreshRunnable)
        if (!receiversRegistered) return
        store.removeChangeListener(storeListener)
        try {
            activity.unregisterReceiver(widgetChangeReceiver)
        } catch (_: Exception) {
        }
        try {
            activity.unregisterReceiver(dateChangeReceiver)
        } catch (_: Exception) {
        }
        receiversRegistered = false
    }

    /**
     * 宿主 Activity 回到前台时调用：检测跨天自动重置周期任务、执行 30 天归档并同步列表。
     */
    fun onHostResume() {
        val today = LocalDate.now()
        val crossedDay = today != lastRenderedDate
        refresh(syncDay = crossedDay)
    }

    fun openCreateDialog(defaultDate: LocalDate = LocalDate.now()) {
        showEditDialog(existing = null, defaultDate = defaultDate)
    }

    fun refresh(syncDay: Boolean = false) {
        val today = LocalDate.now()
        if (syncDay || today != lastRenderedDate) {
            val syncResult = store.syncForNewDay(today)
            lastRenderedDate = today
            if (syncResult.changed) {
                TodoAlarmScheduler.rescheduleAll(activity)
            }
        }

        val isWorkday = TodoRecurrenceEngine.workdayPredicate(calendarRepo)
        updateHeaderAndSummary(today, isWorkday)
        updateModeButtonsUi()
        updateTagChipsUi()

        val rawList = when (viewMode) {
            ViewMode.ALL -> store.search(
                keyword = searchQuery,
                includeArchived = false,
                tagFilter = selectedTagFilter
            )
            ViewMode.TODO_ONLY -> store.search(
                keyword = searchQuery,
                includeArchived = false,
                tagFilter = selectedTagFilter,
                typeFilter = TodoItemType.TIMED_TODO
            )
            ViewMode.NOTE_ONLY -> store.search(
                keyword = searchQuery,
                includeArchived = false,
                tagFilter = selectedTagFilter,
                typeFilter = TodoItemType.PINNED_NOTE
            )
            ViewMode.ARCHIVED -> store.search(
                keyword = searchQuery,
                includeArchived = true,
                tagFilter = selectedTagFilter
            ).filter { it.archived }
        }

        val rows = rawList.map { item ->
            val overdue = TodoRecurrenceEngine.overdueDaysOn(item, today, isWorkday)
            val completedToday = item.isCompletedOn(today)
            val nextDate = if (item.type == TodoItemType.TIMED_TODO) {
                TodoRecurrenceEngine.findNextOccurrence(item, today, isWorkday) ?: item.startDateOrNull()
            } else {
                null
            }
            TodoListAdapter.TodoDisplayRow(
                item = item,
                referenceDate = today,
                isCompleted = completedToday,
                overdueDays = overdue,
                nextOccurrenceDate = nextDate,
                metaSummary = buildItemMetaText(item, nextDate, today, isWorkday)
            )
        }

        val sorted = if (viewMode == ViewMode.ARCHIVED) {
            rows.sortedByDescending { it.item.archivedAtEpochMs ?: it.item.updatedAtEpochMs }
        } else {
            rows.sortedWith(
                compareBy<TodoListAdapter.TodoDisplayRow> { it.isCompleted }
                    .thenByDescending { it.item.isEffectivePinned }
                    .thenByDescending { it.overdueDays > 0 }
                    .thenByDescending { it.overdueDays }
                    .thenByDescending { it.nextOccurrenceDate == today }
                    .thenBy { it.nextOccurrenceDate ?: LocalDate.MAX }
                    .thenBy { it.item.dueHour ?: 24 }
                    .thenBy { it.item.dueMinute ?: 60 }
                    .thenByDescending { it.item.updatedAtEpochMs }
            )
        }

        adapter.submitList(sorted)
        val isEmpty = sorted.isEmpty()
        binding.llTodoEmpty.visibility = if (isEmpty) View.VISIBLE else View.GONE
        binding.rvTodoList.visibility = if (isEmpty) View.GONE else View.VISIBLE
        if (isEmpty) {
            binding.tvTodoEmptyTitle.text = when {
                searchQuery.isNotBlank() -> "未找到匹配「${searchQuery.trim()}」的条目"
                viewMode == ViewMode.ARCHIVED -> "暂无已归档条目"
                viewMode == ViewMode.NOTE_ONLY -> "暂无置顶便签"
                else -> "暂无待办或便签"
            }
        }
    }

    fun focusDate(date: LocalDate) {
        viewMode = ViewMode.TODO_ONLY
        selectedTagFilter = null
        if (searchQuery.isNotEmpty()) {
            searchQuery = ""
            binding.etTodoSearch.setText("")
        }
        refresh(syncDay = false)
        val isWorkday = TodoRecurrenceEngine.workdayPredicate(calendarRepo)
        val targetIdx = adapter.currentList.indexOfFirst { row ->
            row.nextOccurrenceDate == date ||
                TodoRecurrenceEngine.occursOn(row.item, date, isWorkday)
        }
        if (targetIdx >= 0) {
            binding.rvTodoList.scrollToPosition(targetIdx)
        }
    }

    private fun scheduleCoalescedRefresh(syncDay: Boolean) {
        if (syncDay) pendingSyncDay = true
        binding.root.removeCallbacks(coalescedRefreshRunnable)
        binding.root.post(coalescedRefreshRunnable)
    }

    private fun refreshIfListenerDetached() {
        if (!receiversRegistered) {
            scheduleCoalescedRefresh(syncDay = false)
        }
    }

    private fun setupViews() {
        applyStatusBarInsets()

        binding.rvTodoList.layoutManager = LinearLayoutManager(activity)
        binding.rvTodoList.adapter = adapter
        binding.rvTodoList.itemAnimator = null

        binding.btnAddTodo.setOnClickListener { openCreateDialog() }

        binding.etTodoSearch.doAfterTextChanged { editable ->
            searchQuery = editable?.toString().orEmpty()
            binding.btnClearSearch.visibility = if (searchQuery.isEmpty()) View.GONE else View.VISIBLE
            refresh(syncDay = false)
        }
        binding.btnClearSearch.setOnClickListener {
            binding.etTodoSearch.setText("")
        }

        binding.btnModeAll.setOnClickListener { switchMode(ViewMode.ALL) }
        binding.btnModeTodo.setOnClickListener { switchMode(ViewMode.TODO_ONLY) }
        binding.btnModeNote.setOnClickListener { switchMode(ViewMode.NOTE_ONLY) }
        binding.btnModeArchived.setOnClickListener { switchMode(ViewMode.ARCHIVED) }

        binding.chipTagAll.setOnClickListener { switchTag(null) }
        binding.chipTagWork.setOnClickListener { switchTag(TodoTag.WORK) }
        binding.chipTagLife.setOnClickListener { switchTag(TodoTag.LIFE) }
        binding.chipTagImportant.setOnClickListener { switchTag(TodoTag.IMPORTANT) }
    }

    /**
     * 为待办页根容器补充状态栏与左右系统栏安全边距，并为列表底部叠加导航栏高度。
     */
    private fun applyStatusBarInsets() {
        val rootView = binding.root
        val baseLeft = rootView.paddingLeft
        val baseTop = rootView.paddingTop
        val baseRight = rootView.paddingRight
        val baseBottom = rootView.paddingBottom

        val rvBaseLeft = binding.rvTodoList.paddingLeft
        val rvBaseTop = binding.rvTodoList.paddingTop
        val rvBaseRight = binding.rvTodoList.paddingRight
        val rvBaseBottom = binding.rvTodoList.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(rootView) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(
                baseLeft + bars.left,
                baseTop + bars.top,
                baseRight + bars.right,
                baseBottom
            )
            binding.rvTodoList.setPadding(
                rvBaseLeft,
                rvBaseTop,
                rvBaseRight,
                rvBaseBottom + bars.bottom
            )
            insets
        }
        ViewCompat.requestApplyInsets(rootView)
    }

    private fun switchMode(mode: ViewMode) {
        if (viewMode == mode) return
        viewMode = mode
        refresh(syncDay = false)
    }

    private fun switchTag(tag: TodoTag?) {
        selectedTagFilter = if (selectedTagFilter == tag && tag != null) null else tag
        refresh(syncDay = false)
    }

    private fun updateHeaderAndSummary(today: LocalDate, isWorkday: (LocalDate) -> Boolean) {
        val dayInfo = calendarRepo.getDayInfo(today)
        binding.tvTodoHeaderDate.text =
            "${today.year}年${today.monthValue}月${today.dayOfMonth}日 · ${dayInfo.displayLabel}"

        val allItems = store.getAll(includeArchived = true)
        val active = allItems.filter { !it.archived }
        val todayEntries = TodoRecurrenceEngine.buildDailyEntries(active, today, isWorkday, today)
        val todayPending = todayEntries.count { !it.isCompleted }
        val overdueCount = active.count { TodoRecurrenceEngine.overdueDaysOn(it, today, isWorkday) > 0 }
        val notesCount = active.count { it.type == TodoItemType.PINNED_NOTE && !it.completed }
        val archivedCount = allItems.size - active.size

        binding.tvTodoSummaryTitle.text = "今日待办 $todayPending 项 · 逾期 $overdueCount 项"
        binding.tvTodoSummarySub.text = "置顶便签 $notesCount 条 · 已归档 $archivedCount 条 · 完成超 30 天自动归档"
    }

    private fun updateModeButtonsUi() {
        val pairs = listOf(
            binding.btnModeAll to ViewMode.ALL,
            binding.btnModeTodo to ViewMode.TODO_ONLY,
            binding.btnModeNote to ViewMode.NOTE_ONLY,
            binding.btnModeArchived to ViewMode.ARCHIVED
        )
        val activeColor = ContextCompat.getColor(activity, R.color.segment_active_text)
        val inactiveColor = ContextCompat.getColor(activity, R.color.text_secondary)
        for ((tv, mode) in pairs) {
            val active = mode == viewMode
            tv.setBackgroundResource(if (active) R.drawable.bg_segment_active else android.R.color.transparent)
            tv.setTextColor(if (active) activeColor else inactiveColor)
        }
    }

    private fun updateTagChipsUi() {
        val secondary = ContextCompat.getColor(activity, R.color.text_secondary)
        val brand = ContextCompat.getColor(activity, R.color.brand_primary)

        if (selectedTagFilter == null) {
            binding.chipTagAll.setBackgroundResource(R.drawable.bg_pill_primary)
            binding.chipTagAll.setTextColor(brand)
        } else {
            binding.chipTagAll.setBackgroundResource(R.drawable.bg_tile_compact)
            binding.chipTagAll.setTextColor(secondary)
        }

        val tagViews = listOf(
            binding.chipTagWork to TodoTag.WORK,
            binding.chipTagLife to TodoTag.LIFE,
            binding.chipTagImportant to TodoTag.IMPORTANT
        )
        for ((tv, tag) in tagViews) {
            val selected = selectedTagFilter == tag
            if (selected) {
                val bg = ContextCompat.getDrawable(activity, R.drawable.bg_todo_tag_pill)?.mutate()
                if (bg is GradientDrawable) {
                    bg.setColor(tag.bgColorInt)
                    tv.background = bg
                }
                tv.setTextColor(tag.colorInt)
            } else {
                tv.setBackgroundResource(R.drawable.bg_tile_compact)
                tv.setTextColor(secondary)
            }
        }
    }

    private fun handleToggleCompleted(row: TodoListAdapter.TodoDisplayRow) {
        store.toggleCompleted(row.item.id, onDate = row.referenceDate)
        TodoAlarmScheduler.rescheduleAll(activity)
        refreshIfListenerDetached()
        syncWidgetsAsync()
    }

    private fun handleTogglePinned(row: TodoListAdapter.TodoDisplayRow) {
        if (row.item.type == TodoItemType.PINNED_NOTE) {
            Toast.makeText(activity, "无日期便签默认保持置顶", Toast.LENGTH_SHORT).show()
            return
        }
        store.togglePinned(row.item.id)
        refreshIfListenerDetached()
        syncWidgetsAsync()
    }

    private fun syncWidgetsAsync() {
        val appCtx = activity.applicationContext
        activity.lifecycleScope.launch(Dispatchers.IO) {
            WidgetUpdater.updateAll(appCtx)
        }
    }

    // ==================== 现代日期与时间选择器 ====================

    private fun showModernDatePicker(
        title: String,
        initial: LocalDate,
        onPicked: (LocalDate) -> Unit
    ) {
        val initUtcMs = initial.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val picker = MaterialDatePicker.Builder.datePicker()
            .setTitleText(title)
            .setTheme(R.style.ThemeOverlay_NSJ_MaterialCalendar)
            .setSelection(initUtcMs)
            .build()
        picker.addOnPositiveButtonClickListener { utcMs ->
            val picked = Instant.ofEpochMilli(utcMs).atZone(ZoneOffset.UTC).toLocalDate()
            onPicked(picked)
        }
        picker.show(activity.supportFragmentManager, "nsj_todo_date_picker")
    }

    private fun showModernTimePicker(
        initHour: Int?,
        initMinute: Int?,
        onPicked: (Int?, Int?) -> Unit
    ) {
        val pickerSheet = BottomSheetDialog(activity, R.style.ThemeOverlay_NSJ_BottomSheetDialog)
        val inflater = LayoutInflater.from(activity)
        val sb = LayoutModernSheetBinding.inflate(inflater)
        val tb = DialogTimePickerBinding.inflate(inflater)

        tb.tpModernTime.setIs24HourView(true)
        tb.tpModernTime.hour = (initHour ?: 9).coerceIn(0, 23)
        tb.tpModernTime.minute = (initMinute ?: 0).coerceIn(0, 59)

        sb.tvSheetTitle.text = "选择提醒时间"
        sb.flSheetContent.addView(tb.root)
        sb.btnSheetClose.setOnClickListener { pickerSheet.dismiss() }
        sb.llSheetFooter.visibility = View.VISIBLE

        sb.btnSheetNeutral.visibility = View.VISIBLE
        sb.btnSheetNeutral.text = "设为不限"
        sb.btnSheetNeutral.setOnClickListener {
            onPicked(null, null)
            pickerSheet.dismiss()
        }

        sb.btnSheetCancel.visibility = View.VISIBLE
        sb.btnSheetCancel.text = "取消"
        sb.btnSheetCancel.setOnClickListener { pickerSheet.dismiss() }

        sb.btnSheetPrimary.visibility = View.VISIBLE
        sb.btnSheetPrimary.text = "确定"
        sb.btnSheetPrimary.setOnClickListener {
            onPicked(tb.tpModernTime.hour, tb.tpModernTime.minute)
            pickerSheet.dismiss()
        }

        val baseBottomPad = sb.root.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(sb.root) { v, insets ->
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, baseBottomPad + navBars.bottom)
            insets
        }

        pickerSheet.setContentView(sb.root)
        pickerSheet.setOnShowListener {
            val bottomSheet = pickerSheet.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            if (bottomSheet != null) {
                bottomSheet.setBackgroundColor(Color.TRANSPARENT)
                val behavior = BottomSheetBehavior.from(bottomSheet)
                behavior.state = BottomSheetBehavior.STATE_EXPANDED
                behavior.skipCollapsed = true
            }
        }
        pickerSheet.show()
    }

    // ==================== 新增 / 编辑底部弹窗 ====================

    private fun ruleRequiresDatePicker(rule: RecurrenceRule): Boolean = when (rule) {
        RecurrenceRule.ONCE,
        RecurrenceRule.MONTHLY,
        RecurrenceRule.EVERY_N_DAYS,
        RecurrenceRule.EVERY_N_WORKDAYS -> true
        RecurrenceRule.DAILY,
        RecurrenceRule.WEEKLY,
        RecurrenceRule.WORKDAYS_ONLY,
        RecurrenceRule.RESTDAYS_ONLY,
        RecurrenceRule.MONTHLY_NTH_WORKDAY,
        RecurrenceRule.MONTHLY_LAST_WORKDAY -> false
    }

    private fun showEditDialog(
        existing: TodoMemoItem?,
        defaultDate: LocalDate = LocalDate.now()
    ) {
        val sheet = BottomSheetDialog(activity, R.style.ThemeOverlay_NSJ_BottomSheetDialog)
        val db = DialogTodoEditBinding.inflate(LayoutInflater.from(activity))

        var selectedType = existing?.type ?: TodoItemType.TIMED_TODO
        var selectedTag = existing?.tag ?: TodoTag.WORK
        var selectedDate = existing?.startDateOrNull() ?: defaultDate
        var selectedHour: Int? = existing?.dueHour
        var selectedMinute: Int? = existing?.dueMinute
        var selectedRule = existing?.recurrenceRule ?: RecurrenceRule.ONCE
        var selectedPolicy = existing?.nonWorkdayPolicy ?: NonWorkdayPolicy.AS_USUAL
        var selectedReminderLevel = existing?.reminderLevel ?: ReminderLevel.NONE
        var selectedLeadTime = existing?.reminderLeadTime ?: ReminderLeadTime.ON_TIME
        val selectedWeeklyDays = (existing?.weeklyDays ?: emptySet()).toMutableSet()

        db.tvDialogTitle.text = if (existing == null) "新建待办 / 便签" else "编辑待办 / 便签"
        db.etTitle.setText(existing?.title.orEmpty())
        db.etContent.setText(existing?.content.orEmpty())
        db.swPinned.isChecked = existing?.isEffectivePinned ?: false
        db.etIntervalN.setText((existing?.intervalN ?: 1).toString())

        val allRules = RecurrenceRule.entries
        val allPolicies = NonWorkdayPolicy.entries

        val weekViews = listOf(
            db.tvWeek1 to DayOfWeek.MONDAY.value,
            db.tvWeek2 to DayOfWeek.TUESDAY.value,
            db.tvWeek3 to DayOfWeek.WEDNESDAY.value,
            db.tvWeek4 to DayOfWeek.THURSDAY.value,
            db.tvWeek5 to DayOfWeek.FRIDAY.value,
            db.tvWeek6 to DayOfWeek.SATURDAY.value,
            db.tvWeek7 to DayOfWeek.SUNDAY.value
        )

        fun updateTypeUi() {
            val activeText = ContextCompat.getColor(activity, R.color.segment_active_text)
            val secondary = ContextCompat.getColor(activity, R.color.text_secondary)
            val isTimed = selectedType == TodoItemType.TIMED_TODO
            db.btnTypeTimed.setBackgroundResource(if (isTimed) R.drawable.bg_segment_active else android.R.color.transparent)
            db.btnTypeTimed.setTextColor(if (isTimed) activeText else secondary)
            db.btnTypePinnedNote.setBackgroundResource(if (!isTimed) R.drawable.bg_segment_active else android.R.color.transparent)
            db.btnTypePinnedNote.setTextColor(if (!isTimed) activeText else secondary)
            db.llTimedSection.visibility = if (isTimed) View.VISIBLE else View.GONE
            if (!isTimed) {
                db.swPinned.isChecked = true
                db.swPinned.isEnabled = false
            } else {
                db.swPinned.isEnabled = true
            }
        }

        fun updateTagUi() {
            val secondary = ContextCompat.getColor(activity, R.color.text_secondary)
            val map = listOf(
                db.btnTagWork to TodoTag.WORK,
                db.btnTagLife to TodoTag.LIFE,
                db.btnTagImportant to TodoTag.IMPORTANT
            )
            for ((tv, tag) in map) {
                if (selectedTag == tag) {
                    val bg = ContextCompat.getDrawable(activity, R.drawable.bg_todo_tag_pill)?.mutate()
                    if (bg is GradientDrawable) {
                        bg.setColor(tag.bgColorInt)
                        tv.background = bg
                    }
                    tv.setTextColor(tag.colorInt)
                } else {
                    tv.setBackgroundResource(R.drawable.bg_tile_compact)
                    tv.setTextColor(secondary)
                }
            }
        }

        fun updateDateTimeUi() {
            val needsDate = ruleRequiresDatePicker(selectedRule)
            db.btnPickDate.visibility = if (needsDate) View.VISIBLE else View.GONE
            db.tvDateFieldLabel.text = when (selectedRule) {
                RecurrenceRule.ONCE -> "执行日期"
                RecurrenceRule.MONTHLY -> "每月日期"
                RecurrenceRule.EVERY_N_DAYS,
                RecurrenceRule.EVERY_N_WORKDAYS -> "起始日期"
                else -> "执行日期"
            }
            db.tvPickedDate.text = if (selectedRule == RecurrenceRule.MONTHLY) {
                "每月 ${selectedDate.dayOfMonth} 号"
            } else {
                selectedDate.toString()
            }

            if (selectedHour != null) {
                db.tvPickedTime.text = String.format(Locale.US, "%02d:%02d", selectedHour, selectedMinute ?: 0)
            } else {
                db.tvPickedTime.text = "不限"
            }

            when {
                !needsDate -> {
                    db.tvScheduleRuleHint.visibility = View.VISIBLE
                    db.tvScheduleRuleHint.text = if (existing == null) {
                        "无需选择日期，将从今日起按规则自动生效"
                    } else {
                        val anchor = existing.startDateOrNull() ?: LocalDate.now()
                        "按规则自动生效（起始锚点：$anchor）"
                    }
                }
                selectedRule == RecurrenceRule.MONTHLY -> {
                    db.tvScheduleRuleHint.visibility = View.VISIBLE
                    db.tvScheduleRuleHint.text = "将按所选日期的每月 ${selectedDate.dayOfMonth} 号重复（小月自动取当月最后一天）"
                }
                else -> {
                    db.tvScheduleRuleHint.visibility = View.GONE
                }
            }
        }

        fun updateWeeklyUi() {
            val brand = ContextCompat.getColor(activity, R.color.brand_primary)
            val secondary = ContextCompat.getColor(activity, R.color.text_secondary)
            for ((tv, dayVal) in weekViews) {
                val chosen = dayVal in selectedWeeklyDays
                tv.setBackgroundResource(if (chosen) R.drawable.bg_pill_primary else R.drawable.bg_tile_compact)
                tv.setTextColor(if (chosen) brand else secondary)
            }
        }

        fun updateRuleDependentUi() {
            db.tvRecurrenceRule.text = selectedRule.label
            db.tvNonWorkdayPolicy.text = selectedPolicy.label

            val showInterval = selectedRule.usesIntervalN || selectedRule.usesMonthlyNth
            db.llIntervalRow.visibility = if (showInterval) View.VISIBLE else View.GONE
            db.tvIntervalLabel.text = when (selectedRule) {
                RecurrenceRule.EVERY_N_DAYS -> "间隔天数 N（1–366）"
                RecurrenceRule.EVERY_N_WORKDAYS -> "间隔工作日数 N（1–366）"
                RecurrenceRule.MONTHLY_NTH_WORKDAY -> "每月第 N 个工作日（1–31）"
                else -> "间隔参数 N"
            }

            db.llWeeklyDays.visibility = if (selectedRule == RecurrenceRule.WEEKLY) View.VISIBLE else View.GONE
            if (selectedRule == RecurrenceRule.WEEKLY && selectedWeeklyDays.isEmpty()) {
                selectedWeeklyDays.add(LocalDate.now().dayOfWeek.value)
            }
            updateWeeklyUi()

            db.llPolicyRow.visibility = if (selectedRule.supportsNonWorkdayPolicy) View.VISIBLE else View.GONE
            updateDateTimeUi()
        }

        fun updateReminderUi() {
            val brand = ContextCompat.getColor(activity, R.color.brand_primary)
            val rose = ContextCompat.getColor(activity, R.color.brand_rose)
            val secondary = ContextCompat.getColor(activity, R.color.text_secondary)

            fun styleBtn(tv: TextView, selected: Boolean, isStrong: Boolean = false) {
                when {
                    selected && isStrong -> {
                        tv.setBackgroundResource(R.drawable.bg_todo_overdue_pill)
                        tv.setTextColor(rose)
                    }
                    selected -> {
                        tv.setBackgroundResource(R.drawable.bg_pill_primary)
                        tv.setTextColor(brand)
                    }
                    else -> {
                        tv.setBackgroundResource(R.drawable.bg_tile_compact)
                        tv.setTextColor(secondary)
                    }
                }
            }

            styleBtn(db.btnRemNone, selectedReminderLevel == ReminderLevel.NONE)
            styleBtn(db.btnRemNormal, selectedReminderLevel == ReminderLevel.NORMAL)
            styleBtn(db.btnRemStrong, selectedReminderLevel == ReminderLevel.STRONG_ALARM, isStrong = true)

            db.llLeadTimeRow.visibility = if (selectedReminderLevel == ReminderLevel.NONE) View.GONE else View.VISIBLE
            styleBtn(db.btnLeadOnTime, selectedLeadTime == ReminderLeadTime.ON_TIME)
            styleBtn(db.btnLead30Min, selectedLeadTime == ReminderLeadTime.BEFORE_30_MIN)
            styleBtn(db.btnLead1Day, selectedLeadTime == ReminderLeadTime.BEFORE_1_DAY)

            when (selectedReminderLevel) {
                ReminderLevel.NONE -> {
                    db.llReminderHintBox.visibility = View.GONE
                }
                ReminderLevel.NORMAL -> {
                    db.llReminderHintBox.visibility = View.VISIBLE
                    db.tvReminderHint.text = NORMAL_REMINDER_NOTE
                }
                ReminderLevel.STRONG_ALARM -> {
                    db.llReminderHintBox.visibility = View.VISIBLE
                    db.tvReminderHint.text = STRONG_ALARM_NOTE
                }
            }
        }

        fun buildDraftItem(): TodoMemoItem {
            val parsedN = db.etIntervalN.text?.toString()?.trim()?.toIntOrNull()?.coerceIn(1, 366) ?: 1
            val finalN = if (selectedRule == RecurrenceRule.MONTHLY_NTH_WORKDAY) parsedN.coerceIn(1, 31) else parsedN
            val effectiveStartDate = if (ruleRequiresDatePicker(selectedRule)) {
                selectedDate
            } else {
                existing?.startDateOrNull() ?: LocalDate.now()
            }
            return TodoMemoItem(
                id = existing?.id ?: UUID.randomUUID().toString(),
                type = selectedType,
                title = db.etTitle.text?.toString()?.trim().orEmpty().ifEmpty { "待办提醒" },
                content = db.etContent.text?.toString().orEmpty(),
                tag = selectedTag,
                pinned = db.swPinned.isChecked,
                startDateIso = if (selectedType == TodoItemType.TIMED_TODO) effectiveStartDate.toString() else null,
                dueHour = if (selectedType == TodoItemType.TIMED_TODO) selectedHour else null,
                dueMinute = if (selectedType == TodoItemType.TIMED_TODO && selectedHour != null) (selectedMinute ?: 0) else null,
                recurrenceRule = if (selectedType == TodoItemType.TIMED_TODO) selectedRule else RecurrenceRule.ONCE,
                intervalN = finalN,
                weeklyDays = if (selectedRule == RecurrenceRule.WEEKLY) selectedWeeklyDays.toSet() else emptySet(),
                nonWorkdayPolicy = if (selectedRule.supportsNonWorkdayPolicy) selectedPolicy else NonWorkdayPolicy.AS_USUAL,
                reminderLevel = if (selectedType == TodoItemType.TIMED_TODO) selectedReminderLevel else ReminderLevel.NONE,
                reminderLeadTime = selectedLeadTime,
                completed = existing?.completed ?: false,
                completedDates = existing?.completedDates ?: emptySet(),
                completedAtEpochMs = existing?.completedAtEpochMs,
                archived = existing?.archived ?: false,
                archivedAtEpochMs = existing?.archivedAtEpochMs,
                createdAtEpochMs = existing?.createdAtEpochMs ?: System.currentTimeMillis(),
                updatedAtEpochMs = System.currentTimeMillis()
            ).normalized()
        }

        // 事件绑定
        db.btnTypeTimed.setOnClickListener {
            selectedType = TodoItemType.TIMED_TODO
            updateTypeUi()
            updateReminderUi()
        }
        db.btnTypePinnedNote.setOnClickListener {
            selectedType = TodoItemType.PINNED_NOTE
            updateTypeUi()
        }

        db.btnTagWork.setOnClickListener { selectedTag = TodoTag.WORK; updateTagUi() }
        db.btnTagLife.setOnClickListener { selectedTag = TodoTag.LIFE; updateTagUi() }
        db.btnTagImportant.setOnClickListener { selectedTag = TodoTag.IMPORTANT; updateTagUi() }

        db.btnPickRecurrenceRule.setOnClickListener {
            val currentIdx = allRules.indexOf(selectedRule).coerceAtLeast(0)
            ModernOptionPicker.show(
                activity = activity,
                title = "选择循环规则",
                options = allRules.map { it.label },
                selectedIndex = currentIdx
            ) { idx ->
                selectedRule = allRules[idx]
                updateRuleDependentUi()
                updateReminderUi()
            }
        }

        db.btnPickNonWorkdayPolicy.setOnClickListener {
            val currentIdx = allPolicies.indexOf(selectedPolicy).coerceAtLeast(0)
            ModernOptionPicker.show(
                activity = activity,
                title = "遇非工作日处理策略",
                options = allPolicies.map { it.label },
                selectedIndex = currentIdx
            ) { idx ->
                selectedPolicy = allPolicies[idx]
                db.tvNonWorkdayPolicy.text = selectedPolicy.label
            }
        }

        db.btnPickDate.setOnClickListener {
            val pickerTitle = when (selectedRule) {
                RecurrenceRule.ONCE -> "选择执行日期"
                RecurrenceRule.MONTHLY -> "选择每月重复日期"
                else -> "选择起始日期"
            }
            showModernDatePicker(pickerTitle, selectedDate) { picked ->
                selectedDate = picked
                updateDateTimeUi()
            }
        }

        db.btnPickTime.setOnClickListener {
            showModernTimePicker(selectedHour, selectedMinute) { h, m ->
                selectedHour = h
                selectedMinute = m
                if (selectedHour == null && selectedReminderLevel != ReminderLevel.NONE) {
                    selectedReminderLevel = ReminderLevel.NONE
                }
                updateDateTimeUi()
                updateReminderUi()
            }
        }

        for ((tv, dayVal) in weekViews) {
            tv.setOnClickListener {
                if (dayVal in selectedWeeklyDays) {
                    if (selectedWeeklyDays.size > 1) selectedWeeklyDays.remove(dayVal)
                } else {
                    selectedWeeklyDays.add(dayVal)
                }
                updateWeeklyUi()
            }
        }

        db.btnRemNone.setOnClickListener {
            selectedReminderLevel = ReminderLevel.NONE
            updateReminderUi()
        }
        db.btnRemNormal.setOnClickListener {
            selectedReminderLevel = ReminderLevel.NORMAL
            if (selectedHour == null) {
                selectedHour = 9
                selectedMinute = 0
                updateDateTimeUi()
            }
            updateReminderUi()
        }
        db.btnRemStrong.setOnClickListener {
            selectedReminderLevel = ReminderLevel.STRONG_ALARM
            if (selectedHour == null) {
                selectedHour = 9
                selectedMinute = 0
                updateDateTimeUi()
            }
            updateReminderUi()
        }

        db.btnLeadOnTime.setOnClickListener { selectedLeadTime = ReminderLeadTime.ON_TIME; updateReminderUi() }
        db.btnLead30Min.setOnClickListener { selectedLeadTime = ReminderLeadTime.BEFORE_30_MIN; updateReminderUi() }
        db.btnLead1Day.setOnClickListener { selectedLeadTime = ReminderLeadTime.BEFORE_1_DAY; updateReminderUi() }

        if (existing != null) {
            db.btnDialogArchive.visibility = View.VISIBLE
            db.btnDialogArchive.text = if (existing.archived) "恢复" else "归档"
            db.btnDialogArchive.setOnClickListener {
                store.setArchived(existing.id, archived = !existing.archived)
                TodoAlarmScheduler.rescheduleAll(activity)
                refreshIfListenerDetached()
                syncWidgetsAsync()
                Toast.makeText(activity, if (existing.archived) "已移出归档" else "已归档", Toast.LENGTH_SHORT).show()
                sheet.dismiss()
            }

            db.btnDialogDelete.visibility = View.VISIBLE
            db.btnDialogDelete.setOnClickListener {
                MaterialAlertDialogBuilder(activity)
                    .setBackground(ContextCompat.getDrawable(activity, R.drawable.bg_dialog_surface))
                    .setTitle("删除条目")
                    .setMessage("确认永久删除「${existing.title}」？")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("删除") { _, _ ->
                        store.delete(existing.id)
                        TodoAlarmScheduler.rescheduleAll(activity)
                        refreshIfListenerDetached()
                        syncWidgetsAsync()
                        sheet.dismiss()
                    }
                    .show()
            }
        }

        db.btnDialogCancel.setOnClickListener { sheet.dismiss() }
        db.btnDialogSave.setOnClickListener {
            val rawTitle = db.etTitle.text?.toString()?.trim().orEmpty()
            if (rawTitle.isEmpty()) {
                Toast.makeText(activity, "请输入标题", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            store.upsert(buildDraftItem().copy(title = rawTitle))
            TodoAlarmScheduler.rescheduleAll(activity)
            refreshIfListenerDetached()
            syncWidgetsAsync()
            sheet.dismiss()
        }

        // 统一 BottomSheet 透明圆角容器 + 底部导航栏与键盘安全边距
        val baseBottomPad = db.llDialogRoot.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(db.llDialogRoot) { view, insets ->
            val bottomInset = insets.getInsets(
                WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.ime()
            ).bottom
            view.setPadding(
                view.paddingLeft,
                view.paddingTop,
                view.paddingRight,
                baseBottomPad + bottomInset
            )
            insets
        }

        sheet.setContentView(db.root)
        @Suppress("DEPRECATION")
        sheet.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        sheet.setOnShowListener {
            val bottomSheet = sheet.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            if (bottomSheet != null) {
                bottomSheet.setBackgroundColor(Color.TRANSPARENT)
                val behavior = BottomSheetBehavior.from(bottomSheet)
                behavior.state = BottomSheetBehavior.STATE_EXPANDED
                behavior.skipCollapsed = true
            }
        }

        updateTypeUi()
        updateTagUi()
        updateRuleDependentUi()
        updateReminderUi()

        sheet.show()
    }

    private fun buildItemMetaText(
        item: TodoMemoItem,
        nextDate: LocalDate?,
        today: LocalDate,
        isWorkday: (LocalDate) -> Boolean
    ): String {
        if (item.type == TodoItemType.PINNED_NOTE) {
            return if (item.archived) "无日期便签 · 已归档" else "无日期置顶便签 · 随时记录"
        }
        val parts = ArrayList<String>(4)
        val displayDate = when {
            item.recurrenceRule == RecurrenceRule.ONCE ->
                TodoRecurrenceEngine.resolveOnceEffectiveDate(item, isWorkday) ?: item.startDateOrNull()
            nextDate != null -> nextDate
            else -> item.startDateOrNull()
        }
        if (displayDate != null) {
            val dateLabel = when (displayDate) {
                today -> "今天"
                today.plusDays(1) -> "明天"
                else -> displayDate.toString()
            }
            val timeStr = item.formatDueTime()
            parts.add(if (timeStr.isNotEmpty()) "$dateLabel $timeStr" else dateLabel)
        }

        val ruleLabel = when (item.recurrenceRule) {
            RecurrenceRule.EVERY_N_DAYS -> "每 ${item.intervalN} 天"
            RecurrenceRule.EVERY_N_WORKDAYS -> "每 ${item.intervalN} 个工作日"
            RecurrenceRule.MONTHLY_NTH_WORKDAY -> "每月第 ${item.intervalN} 个工作日"
            RecurrenceRule.WEEKLY -> {
                if (item.weeklyDays.isEmpty()) {
                    "每周"
                } else {
                    val names = item.weeklyDays.sorted().joinToString("、") { isoDayCn(it) }
                    "每周$names"
                }
            }
            else -> item.recurrenceRule.label
        }
        parts.add(ruleLabel)

        if (item.recurrenceRule.supportsNonWorkdayPolicy && item.nonWorkdayPolicy != NonWorkdayPolicy.AS_USUAL) {
            parts.add(item.nonWorkdayPolicy.label)
        }
        when (item.reminderLevel) {
            ReminderLevel.NORMAL ->
                parts.add("普通提醒·${item.reminderLeadTime.label}")
            ReminderLevel.STRONG_ALARM ->
                parts.add("应用内闹钟·${item.reminderLeadTime.label}")
            ReminderLevel.NONE -> Unit
        }
        return parts.joinToString(" · ")
    }

    private fun isoDayCn(isoDay: Int): String = when (isoDay) {
        1 -> "一"
        2 -> "二"
        3 -> "三"
        4 -> "四"
        5 -> "五"
        6 -> "六"
        7 -> "日"
        else -> ""
    }

    companion object {
        private const val NORMAL_REMINDER_NOTE =
            "普通提醒将在到点时发送应用内轻量提醒，划掉待办自动取消。"
        private const val STRONG_ALARM_NOTE =
            "强提醒将使用应用内全屏锁屏闹钟，划掉待办自动取消。"
    }
}
