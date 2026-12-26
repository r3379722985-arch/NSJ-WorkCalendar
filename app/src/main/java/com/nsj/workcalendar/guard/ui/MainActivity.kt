package com.nsj.workcalendar.guard.ui

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.datepicker.MaterialDatePicker
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.nsj.workcalendar.guard.R
import com.nsj.workcalendar.guard.alarm.WorkAlarmScheduler
import com.nsj.workcalendar.guard.data.AlarmRepeatMode
import com.nsj.workcalendar.guard.data.BackupManager
import com.nsj.workcalendar.guard.data.CalendarRepository
import com.nsj.workcalendar.guard.data.DayInfo
import com.nsj.workcalendar.guard.data.DayType
import com.nsj.workcalendar.guard.data.LeaveType
import com.nsj.workcalendar.guard.data.LunarCalendar
import com.nsj.workcalendar.guard.data.PunchHistoryStore
import com.nsj.workcalendar.guard.data.TextRuleParser
import com.nsj.workcalendar.guard.data.WorkAlarm
import com.nsj.workcalendar.guard.data.WorkLifeAnalytics
import com.nsj.workcalendar.guard.data.YearCalendar
import com.nsj.workcalendar.guard.databinding.ActivityMainBinding
import com.nsj.workcalendar.guard.databinding.DialogAlarmEditBinding
import com.nsj.workcalendar.guard.databinding.DialogBatchMarkBinding
import com.nsj.workcalendar.guard.databinding.DialogDayEditBinding
import com.nsj.workcalendar.guard.databinding.DialogMonthStatsBinding
import com.nsj.workcalendar.guard.databinding.DialogOvertimePayBinding
import com.nsj.workcalendar.guard.databinding.DialogPersonalSettingsBinding
import com.nsj.workcalendar.guard.databinding.DialogTimePickerBinding
import com.nsj.workcalendar.guard.databinding.DialogWidgetStyleBinding
import com.nsj.workcalendar.guard.databinding.DialogYearMonthPickerBinding
import com.nsj.workcalendar.guard.databinding.DialogYearOverviewBinding
import com.nsj.workcalendar.guard.databinding.LayoutModernSheetBinding
import com.nsj.workcalendar.guard.guard.ClockStateStore
import com.nsj.workcalendar.guard.guard.GuardAlarmReceiver
import com.nsj.workcalendar.guard.guard.GuardAlarmService
import com.nsj.workcalendar.guard.guard.GuardHealth
import com.nsj.workcalendar.guard.guard.MonitorService
import com.nsj.workcalendar.guard.guard.UsageStatsChecker
import com.nsj.workcalendar.guard.guard.WorkdayResolver
import com.nsj.workcalendar.guard.todo.TodoAlarmScheduler
import com.nsj.workcalendar.guard.todo.TodoMemoStore
import com.nsj.workcalendar.guard.todo.TodoRecurrenceEngine
import com.nsj.workcalendar.guard.todo.TodoTabController
import com.nsj.workcalendar.guard.widget.WidgetRenderHelper
import com.nsj.workcalendar.guard.widget.WidgetStylePrefs
import com.nsj.workcalendar.guard.widget.WidgetUpdater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_OPEN_TAB = "extra_open_tab"
        const val EXTRA_TRIGGER_CHECK = "extra_trigger_check"
        const val EXTRA_TODO_DATE = "extra_todo_date"
        const val ACTION_SHORTCUT_CHECK_NOW = "com.nsj.workcalendar.guard.SHORTCUT_CHECK_NOW"
        const val ACTION_SHORTCUT_MISSING_PUNCH = "com.nsj.workcalendar.guard.SHORTCUT_MISSING_PUNCH"
        const val ACTION_SHORTCUT_MONTH_STATS = "com.nsj.workcalendar.guard.SHORTCUT_MONTH_STATS"
        const val ACTION_SHORTCUT_QUICK_MARK = "com.nsj.workcalendar.guard.SHORTCUT_QUICK_MARK"
        const val TAB_CALENDAR = 0
        const val TAB_ALARM = 1
        const val TAB_GUARD = 2
        const val TAB_IMPORT = 3
        const val TAB_TODO = 4
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var repo: CalendarRepository
    private lateinit var dayAdapter: CalendarDayAdapter
    private lateinit var alarmAdapter: AlarmListAdapter
    private lateinit var todoTabController: TodoTabController

    private var currentYearMonth: YearMonth = YearMonth.now()
    private var selectedDate: LocalDate = LocalDate.now()
    private var pendingParsedCalendar: YearCalendar? = null
    private var ringtonePickerCallback: ((String, String) -> Unit)? = null
    private var isRefreshingGuardUi = false
    private var activeTab: Int = TAB_CALENDAR
    private var tabCalendarDirty = true
    private var tabAlarmDirty = true
    private var tabGuardDirty = true
    private var tabTodoDirty = false
    private var isFirstResume = true
    private var isSyncingUsageAsync = false

    private val todoStoreCalendarSyncListener: () -> Unit = {
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                if (activeTab == TAB_CALENDAR) {
                    refreshCalendarTodoLinkage()
                } else {
                    tabCalendarDirty = true
                }
            }
        }
    }

    private val ringtonePickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val data = result.data ?: return@registerForActivityResult
        val uri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            data.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            data.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
        }
        val uriStr = uri?.toString().orEmpty()
        val title = if (uri == null) {
            "系统默认闹钟铃声"
        } else {
            try {
                RingtoneManager.getRingtone(this, uri)?.getTitle(this).orEmpty().ifBlank { "自定义铃声" }
            } catch (_: Exception) {
                "自定义铃声"
            }
        }
        ringtonePickerCallback?.invoke(uriStr, title)
        ringtonePickerCallback = null
    }

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            Toast.makeText(this, "请允许通知权限，确保锁屏响铃可见", Toast.LENGTH_LONG).show()
        }
        markAllTabsDirty()
        refreshActiveTab()
    }

    // SAF 导出 JSON 全量备份
    private val exportBackupLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val json = BackupManager.exportFullBackupJson(this@MainActivity)
                    contentResolver.openOutputStream(uri)?.use { os ->
                        os.write(json.toByteArray(Charsets.UTF_8))
                    }
                }
                Toast.makeText(this@MainActivity, "已导出全量备份", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity, "导出失败：${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    // SAF 恢复 JSON 备份
    private val importBackupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            try {
                val msg = withContext(Dispatchers.IO) {
                    val json = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                        ?: throw IllegalStateException("无法读取文件")
                    val res = BackupManager.importFullBackupJson(this@MainActivity, json)
                    WorkAlarmScheduler.rescheduleAll(this@MainActivity)
                    GuardAlarmReceiver.scheduleAllAlarms(this@MainActivity)
                    TodoAlarmScheduler.rescheduleAll(this@MainActivity)
                    WidgetUpdater.updateAll(this@MainActivity)
                    res
                }
                markAllTabsDirty()
                refreshActiveTab()
                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity, "恢复失败：${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    // SAF 导出本月考勤 CSV
    private val exportCsvLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val ym = currentYearMonth
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val csv = BackupManager.exportMonthCsv(this@MainActivity, ym)
                    contentResolver.openOutputStream(uri)?.use { os ->
                        os.write(csv.toByteArray(Charsets.UTF_8))
                    }
                }
                Toast.makeText(this@MainActivity, "已导出 ${ym.year}年${ym.monthValue}月 考勤表", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity, "导出失败：${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setupEdgeToEdgeAndCutout()
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyCutoutWindowInsets()

        repo = CalendarRepository(this)
        todoTabController = TodoTabController(this, binding.todoTabContent, repo)
        todoTabController.registerReceivers()
        TodoMemoStore.getInstance(applicationContext).addChangeListener(todoStoreCalendarSyncListener)
        setupBottomNav()
        setupCalendarTab()
        setupAlarmTab()
        setupGuardTab()
        setupImportTab()

        // 仅渲染当前可见页，减少首帧主线程阻塞
        val handledSpecialIntent = handleIncomingIntent(intent)
        if (!handledSpecialIntent) {
            refreshCalendarTab()
            tabCalendarDirty = false
        }

        // 将包扫描、闹钟重排、小组件刷新和后台服务拉起延后至首帧之后异步执行，显著加快冷启动
        window.decorView.post {
            runDeferredStartupTasks()
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun setupEdgeToEdgeAndCutout() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                } else {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
        }
        val isNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !isNight
            isAppearanceLightNavigationBars = !isNight
        }
    }

    private fun applyCutoutWindowInsets() {
        val scrollTabs = listOf(binding.tabCalendar, binding.tabGuard, binding.tabImport)
        val scrollBase = scrollTabs.map { v -> intArrayOf(v.paddingLeft, v.paddingTop, v.paddingRight, v.paddingBottom) }
        val alarmBase = intArrayOf(binding.tabAlarm.paddingLeft, binding.tabAlarm.paddingTop, binding.tabAlarm.paddingRight, binding.tabAlarm.paddingBottom)
        val rvAlarmBase = intArrayOf(binding.rvAlarmList.paddingLeft, binding.rvAlarmList.paddingTop, binding.rvAlarmList.paddingRight, binding.rvAlarmList.paddingBottom)

        val dockLp = binding.bottomNav.layoutParams as ViewGroup.MarginLayoutParams
        val dockBase = intArrayOf(dockLp.leftMargin, dockLp.topMargin, dockLp.rightMargin, dockLp.bottomMargin)
        val fabLp = binding.fabAddAlarm.layoutParams as ViewGroup.MarginLayoutParams
        val fabBase = intArrayOf(fabLp.leftMargin, fabLp.topMargin, fabLp.rightMargin, fabLp.bottomMargin)
        val todoPadBase = intArrayOf(
            binding.pageTodo.paddingLeft,
            binding.pageTodo.paddingTop,
            binding.pageTodo.paddingRight,
            binding.pageTodo.paddingBottom
        )
        val scrimBaseHeight = binding.vBottomScrim.layoutParams.height

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())

            scrollTabs.forEachIndexed { idx, v ->
                val b = scrollBase[idx]
                v.setPadding(b[0] + bars.left, b[1] + bars.top, b[2] + bars.right, b[3] + bars.bottom)
            }
            binding.tabAlarm.setPadding(alarmBase[0] + bars.left, alarmBase[1] + bars.top, alarmBase[2] + bars.right, alarmBase[3])
            binding.rvAlarmList.setPadding(rvAlarmBase[0], rvAlarmBase[1], rvAlarmBase[2], rvAlarmBase[3] + bars.bottom)

            binding.vBottomScrim.layoutParams = binding.vBottomScrim.layoutParams.apply {
                height = scrimBaseHeight + bars.bottom
            }
            (binding.bottomNav.layoutParams as ViewGroup.MarginLayoutParams).apply {
                leftMargin = dockBase[0] + bars.left
                rightMargin = dockBase[2] + bars.right
                bottomMargin = dockBase[3] + bars.bottom
                binding.bottomNav.layoutParams = this
            }
            (binding.fabAddAlarm.layoutParams as ViewGroup.MarginLayoutParams).apply {
                rightMargin = fabBase[2] + bars.right
                bottomMargin = fabBase[3] + bars.bottom
                binding.fabAddAlarm.layoutParams = this
            }
            binding.pageTodo.setPadding(
                todoPadBase[0] + bars.left,
                todoPadBase[1] + bars.top,
                todoPadBase[2] + bars.right,
                todoPadBase[3]
            )
            insets
        }
        ViewCompat.requestApplyInsets(binding.root)
    }

    private fun runDeferredStartupTasks() {
        lifecycleScope.launch {
            val detectedNewApp = withContext(Dispatchers.IO) {
                ClockStateStore.ensurePrimaryUsageStatsMode(this@MainActivity)
                val detected = autoDetectIhrAppIfEmpty()
                if (ClockStateStore.isUsageStatsMode(this@MainActivity)) {
                    val status = ClockStateStore.getTodayWorkdayStatus(this@MainActivity)
                    if (!ClockStateStore.isWorkdaysOnly(this@MainActivity) || status.isWorkday) {
                        UsageStatsChecker.syncTodayStatus(this@MainActivity, saveLog = true)
                    }
                }
                WorkAlarmScheduler.rescheduleAll(this@MainActivity)
                GuardAlarmReceiver.scheduleAllAlarms(this@MainActivity)
                WorkLifeAnalytics.markSelfHealed(this@MainActivity)
                WidgetUpdater.updateAll(this@MainActivity)
                detected
            }
            MonitorService.ensureRunning(this@MainActivity)
            if (detectedNewApp || activeTab == TAB_CALENDAR || activeTab == TAB_GUARD) {
                markAllTabsDirty()
                refreshActiveTab()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onDestroy() {
        TodoMemoStore.getInstance(applicationContext).removeChangeListener(todoStoreCalendarSyncListener)
        if (::todoTabController.isInitialized) {
            todoTabController.unregisterReceivers()
        }
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        if (isFirstResume) {
            isFirstResume = false
            return
        }
        if (::todoTabController.isInitialized) {
            if (activeTab == TAB_TODO) {
                tabTodoDirty = false
                todoTabController.onHostResume()
            } else {
                TodoMemoStore.getInstance(applicationContext).syncForNewDay(LocalDate.now())
                tabTodoDirty = true
            }
        }
        tabCalendarDirty = true
        tabAlarmDirty = true
        tabGuardDirty = true
        if (activeTab != TAB_TODO) {
            refreshActiveTab()
        }
        lifecycleScope.launch(Dispatchers.IO) {
            if (WorkLifeAnalytics.shouldSelfHeal(this@MainActivity)) {
                WorkLifeAnalytics.markSelfHealed(this@MainActivity)
                WorkAlarmScheduler.rescheduleAll(this@MainActivity)
                GuardAlarmReceiver.scheduleAllAlarms(this@MainActivity)
            }
            WidgetUpdater.updateAll(this@MainActivity)
        }
    }

    private fun handleIncomingIntent(intent: Intent?): Boolean {
        if (intent == null) return false
        when (intent.action) {
            ACTION_SHORTCUT_MISSING_PUNCH -> {
                intent.action = null
                binding.bottomNav.selectedItemId = R.id.nav_guard
                binding.root.post { showMissingPunches() }
                return true
            }

            ACTION_SHORTCUT_CHECK_NOW -> {
                intent.action = null
                binding.bottomNav.selectedItemId = R.id.nav_guard
                binding.root.post { syncUsageStatsInBackground(showToast = true) }
                return true
            }

            ACTION_SHORTCUT_MONTH_STATS -> {
                intent.action = null
                binding.bottomNav.selectedItemId = R.id.nav_calendar
                binding.root.post { showMonthStatsDialog() }
                return true
            }

            ACTION_SHORTCUT_QUICK_MARK -> {
                intent.action = null
                binding.bottomNav.selectedItemId = R.id.nav_guard
                binding.root.post { showManualMarkDialog() }
                return true
            }
        }

        val todoDateRaw = intent.getStringExtra(EXTRA_TODO_DATE)?.trim()
        val parsedTodoDate = todoDateRaw?.takeIf { it.isNotEmpty() }?.let { raw ->
            try {
                LocalDate.parse(raw)
            } catch (_: Exception) {
                null
            }
        }
        if (todoDateRaw != null) {
            intent.removeExtra(EXTRA_TODO_DATE)
        }

        val tab = intent.getIntExtra(EXTRA_OPEN_TAB, TAB_CALENDAR)
        val hasExplicitTab = intent.hasExtra(EXTRA_OPEN_TAB)
        if (hasExplicitTab) {
            intent.removeExtra(EXTRA_OPEN_TAB)
            val navId = when (tab) {
                TAB_TODO -> R.id.nav_todo
                TAB_ALARM -> R.id.nav_alarm
                TAB_GUARD -> R.id.nav_guard
                TAB_IMPORT -> R.id.nav_import
                else -> R.id.nav_calendar
            }
            if (parsedTodoDate != null) {
                selectedDate = parsedTodoDate
                currentYearMonth = YearMonth.from(parsedTodoDate)
                tabCalendarDirty = true
            }
            binding.bottomNav.selectedItemId = navId
            if (tab == TAB_TODO && parsedTodoDate != null && ::todoTabController.isInitialized) {
                todoTabController.focusDate(parsedTodoDate)
            }
        }
        if (intent.getBooleanExtra(EXTRA_TRIGGER_CHECK, false)) {
            intent.removeExtra(EXTRA_TRIGGER_CHECK)
            binding.root.post { syncUsageStatsInBackground(showToast = true) }
            return true
        }
        return hasExplicitTab
    }

    private fun setupBottomNav() {
        binding.bottomNav.setOnItemSelectedListener { item ->
            binding.tabCalendar.visibility = View.GONE
            binding.pageTodo.visibility = View.GONE
            binding.tabAlarm.visibility = View.GONE
            binding.tabGuard.visibility = View.GONE
            binding.tabImport.visibility = View.GONE
            binding.fabAddAlarm.visibility = View.GONE

            when (item.itemId) {
                R.id.nav_calendar -> {
                    activeTab = TAB_CALENDAR
                    binding.tabCalendar.visibility = View.VISIBLE
                    if (tabCalendarDirty) {
                        refreshCalendarTab()
                        tabCalendarDirty = false
                    }
                }

                R.id.nav_todo -> {
                    activeTab = TAB_TODO
                    binding.pageTodo.visibility = View.VISIBLE
                    if (tabTodoDirty) {
                        tabTodoDirty = false
                        todoTabController.refresh(syncDay = false)
                    }
                }

                R.id.nav_alarm -> {
                    activeTab = TAB_ALARM
                    binding.tabAlarm.visibility = View.VISIBLE
                    binding.fabAddAlarm.visibility = View.VISIBLE
                    if (tabAlarmDirty) {
                        refreshAlarmTab()
                        tabAlarmDirty = false
                    }
                }

                R.id.nav_guard -> {
                    activeTab = TAB_GUARD
                    binding.tabGuard.visibility = View.VISIBLE
                    if (tabGuardDirty) {
                        refreshGuardTab()
                        tabGuardDirty = false
                    }
                }

                R.id.nav_import -> {
                    activeTab = TAB_IMPORT
                    binding.tabImport.visibility = View.VISIBLE
                }
            }
            true
        }
    }

    private fun markAllTabsDirty() {
        tabCalendarDirty = true
        tabAlarmDirty = true
        tabGuardDirty = true
        tabTodoDirty = true
    }

    private fun refreshActiveTab() {
        when (activeTab) {
            TAB_CALENDAR -> {
                refreshCalendarTab()
                tabCalendarDirty = false
            }

            TAB_TODO -> {
                tabTodoDirty = false
                if (::todoTabController.isInitialized) {
                    todoTabController.refresh(syncDay = false)
                }
            }

            TAB_ALARM -> {
                refreshAlarmTab()
                tabAlarmDirty = false
            }

            TAB_GUARD -> {
                refreshGuardTab()
                tabGuardDirty = false
            }
        }
    }

    private fun refreshAllTabs() {
        markAllTabsDirty()
        refreshActiveTab()
    }

    private fun scheduleAlarmsAndWidgetsAsync() {
        lifecycleScope.launch(Dispatchers.IO) {
            WorkAlarmScheduler.rescheduleAll(this@MainActivity)
            GuardAlarmReceiver.scheduleAllAlarms(this@MainActivity)
            WidgetUpdater.updateAll(this@MainActivity)
        }
    }

    // ==================== 现代二级弹窗与底部抽屉辅助 ====================

    private fun modernDialogBuilder(): MaterialAlertDialogBuilder =
        MaterialAlertDialogBuilder(this)
            .setBackground(ContextCompat.getDrawable(this, R.drawable.bg_dialog_surface))

    private fun showModernSheet(
        title: String,
        contentView: View,
        primaryText: String? = "关闭",
        onPrimary: ((BottomSheetDialog) -> Unit)? = null,
        cancelText: String? = null,
        neutralText: String? = null,
        onNeutral: ((BottomSheetDialog) -> Unit)? = null,
        hasInput: Boolean = false
    ): BottomSheetDialog {
        val sheet = BottomSheetDialog(this, R.style.ThemeOverlay_NSJ_BottomSheetDialog)
        val sb = LayoutModernSheetBinding.inflate(layoutInflater)
        sb.tvSheetTitle.text = title
        sb.flSheetContent.addView(contentView)

        sb.btnSheetClose.setOnClickListener { sheet.dismiss() }

        if (primaryText == null && cancelText == null && neutralText == null) {
            sb.llSheetFooter.visibility = View.GONE
        } else {
            sb.llSheetFooter.visibility = View.VISIBLE
            if (neutralText != null) {
                sb.btnSheetNeutral.visibility = View.VISIBLE
                sb.btnSheetNeutral.text = neutralText
                sb.btnSheetNeutral.setOnClickListener {
                    onNeutral?.invoke(sheet) ?: sheet.dismiss()
                }
            }
            if (cancelText != null) {
                sb.btnSheetCancel.visibility = View.VISIBLE
                sb.btnSheetCancel.text = cancelText
                sb.btnSheetCancel.setOnClickListener { sheet.dismiss() }
            }
            if (primaryText != null) {
                sb.btnSheetPrimary.visibility = View.VISIBLE
                sb.btnSheetPrimary.text = primaryText
                sb.btnSheetPrimary.setOnClickListener {
                    if (onPrimary != null) onPrimary(sheet) else sheet.dismiss()
                }
            } else {
                sb.btnSheetPrimary.visibility = View.GONE
            }
        }

        val baseBottomPad = sb.root.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(sb.root) { v, insets ->
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, baseBottomPad + navBars.bottom)
            insets
        }

        sheet.setContentView(sb.root)
        if (hasInput) {
            @Suppress("DEPRECATION")
            sheet.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        sheet.setOnShowListener {
            val bottomSheet = sheet.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            if (bottomSheet != null) {
                bottomSheet.setBackgroundColor(Color.TRANSPARENT)
                val behavior = BottomSheetBehavior.from(bottomSheet)
                behavior.state = BottomSheetBehavior.STATE_EXPANDED
                behavior.skipCollapsed = true
            }
        }
        sheet.show()
        return sheet
    }

    private fun showModernDatePicker(title: String, initial: LocalDate, onPicked: (LocalDate) -> Unit) {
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
        picker.show(supportFragmentManager, "nsj_date_picker")
    }

    private fun showModernTimePicker(title: String, initHour: Int, initMinute: Int, onPicked: (Int, Int) -> Unit) {
        val tb = DialogTimePickerBinding.inflate(LayoutInflater.from(this))
        tb.tpModernTime.setIs24HourView(true)
        tb.tpModernTime.hour = initHour.coerceIn(0, 23)
        tb.tpModernTime.minute = initMinute.coerceIn(0, 59)
        showModernSheet(
            title = title,
            contentView = tb.root,
            primaryText = "确定",
            cancelText = "取消",
            onPrimary = { sheet ->
                onPicked(tb.tpModernTime.hour, tb.tpModernTime.minute)
                sheet.dismiss()
            }
        )
    }

    // ==================== TAB 1: 日历 ====================

    @SuppressLint("ClickableViewAccessibility")
    private fun setupCalendarTab() {
        dayAdapter = CalendarDayAdapter(
            onDayClick = { info ->
                if (selectedDate == info.date) {
                    showEditDayDialog(info.date)
                } else {
                    selectedDate = info.date
                    refreshCalendarTab()
                }
            },
            onDayLongClick = { info ->
                selectedDate = info.date
                refreshCalendarTab()
                showEditDayDialog(info.date)
            }
        )
        binding.rvCalendarGrid.layoutManager = GridLayoutManager(this, 7)
        binding.rvCalendarGrid.adapter = dayAdapter

        // 日历网格左右手势滑动切换月份
        val gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                if (e1 == null) return false
                val dx = e2.x - e1.x
                val dy = e2.y - e1.y
                if (abs(dx) > 90 && abs(dx) > abs(dy) * 1.4f && abs(velocityX) > 180) {
                    if (dx < 0) switchMonth(1) else switchMonth(-1)
                    return true
                }
                return false
            }
        })
        binding.rvCalendarGrid.setOnTouchListener { _, event ->
            gestureDetector.onTouchEvent(event)
            false
        }

        binding.btnPrevMonth.setOnClickListener { switchMonth(-1) }
        binding.btnNextMonth.setOnClickListener { switchMonth(1) }
        binding.btnJumpToday.setOnClickListener {
            selectedDate = LocalDate.now()
            currentYearMonth = YearMonth.from(selectedDate)
            refreshCalendarTab()
        }
        binding.tvHeroTitle.setOnClickListener { showYearMonthPickerDialog() }
        binding.tvMonthWorkBadge.setOnClickListener { showYearMonthPickerDialog() }
        binding.btnWidgetStyle.setOnClickListener { showWidgetStyleDialog() }
        binding.btnQuickSetWorkday.setOnClickListener { quickSetSelectedDayType(DayType.WORKDAY) }
        binding.btnQuickSetRest.setOnClickListener { quickSetSelectedDayType(DayType.REST_DAY) }
        binding.btnQuickMoreDayEdit.setOnClickListener { showEditDayDialog(selectedDate) }
        binding.btnMonthStats.setOnClickListener { showMonthStatsDialog() }
        binding.btnBatchMark.setOnClickListener { showBatchMarkDialog() }
        binding.btnYearOverview.setOnClickListener { showYearOverviewDialog() }
        binding.tvYearSummaryBadge.setOnClickListener { showYearOverviewDialog() }
        binding.tvPaydayBadge.setOnClickListener { showPersonalSettingsDialog() }
        binding.llHeroPunchLink.setOnClickListener {
            binding.bottomNav.selectedItemId = R.id.nav_guard
        }
        binding.btnEditSelectedDay.setOnClickListener { showEditDayDialog(selectedDate) }
        binding.btnEditSelectedPunch.setOnClickListener { showEditPunchDialog(selectedDate) }
        binding.btnSelectedDateAddTodo.setOnClickListener {
            if (::todoTabController.isInitialized) {
                todoTabController.openCreateDialog(selectedDate)
            }
        }
        binding.btnSelectedDateViewTodo.setOnClickListener {
            binding.bottomNav.selectedItemId = R.id.nav_todo
            if (::todoTabController.isInitialized) {
                todoTabController.focusDate(selectedDate)
            }
        }
    }

    private fun switchMonth(deltaMonths: Long) {
        currentYearMonth = currentYearMonth.plusMonths(deltaMonths)
        selectedDate = currentYearMonth.atDay(1)
        binding.rvCalendarGrid.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        refreshCalendarTab()
    }

    private fun refreshCalendarTab() {
        val today = LocalDate.now()
        val yearCal = repo.getYearCalendar(currentYearMonth.year)
        val (yearWork, yearRest) = repo.getYearStats(currentYearMonth.year)
        val todayInfo = if (today.year == currentYearMonth.year) {
            CalendarRepository.resolveDayInfo(today, yearCal)
        } else {
            repo.getDayInfo(today)
        }
        val annualBal = WorkLifeAnalytics.computeAnnualLeaveBalance(
            yearCal,
            WorkLifeAnalytics.getAnnualLeaveQuota(this)
        )

        // 顶部编辑感大标题 + 年假余额
        binding.tvHeroTitle.text = "${currentYearMonth.year}年${currentYearMonth.monthValue}月 ▾"
        binding.tvYearSummaryBadge.text = "全年 工${yearWork} · 休${yearRest} · 年假余 ${annualBal.remainingDays}/${annualBal.totalDays}"

        // Bento 左主卡：今日大号数字 + 班休/请假胶囊 + 在岗进度条 + 发薪日
        binding.tvBentoTodayNum.text = today.dayOfMonth.toString()
        val (todayBg, todayColRes) = WidgetRenderHelper.badgeStyleRes(todayInfo)
        binding.tvBentoTodayBadge.text = todayInfo.displayLabel
        binding.tvBentoTodayBadge.setBackgroundResource(todayBg)
        binding.tvBentoTodayBadge.setTextColor(ContextCompat.getColor(this, todayColRes))
        binding.tvHeroSubStats.text = repo.getNextAlarmSummary()
        binding.tvHeroCountdown.text = repo.getCountdownText(today)

        val (ssH, ssM) = ClockStateStore.getShiftStart(this)
        val (seH, seM) = ClockStateStore.getShiftEnd(this)
        val offWork = WorkLifeAnalytics.computeOffWorkProgress(
            isWorkday = todayInfo.isEffectiveWorkingDay,
            now = LocalTime.now(),
            shiftStart = LocalTime.of(ssH, ssM),
            shiftEnd = LocalTime.of(seH, seM)
        )
        if (offWork.isWorkday) {
            binding.llWorkProgressSection.visibility = View.VISIBLE
            binding.pbWorkProgress.progress = offWork.progressPercent
            binding.tvOffWorkCountdown.text = offWork.statusText
        } else {
            binding.llWorkProgressSection.visibility = View.GONE
        }

        val payday = WorkLifeAnalytics.computePaydayCountdown(
            today = today,
            payDayOfMonth = WorkLifeAnalytics.getPayDayOfMonth(this),
            resolveDayInfo = { d -> repo.getDayInfo(d) }
        )
        binding.tvPaydayBadge.text = if (payday.enabled) payday.summaryText else "点击设置发薪日"

        // Bento 右双格：上班/下班液态玻璃小卡
        val mDone = ClockStateStore.isMorningDoneToday(this)
        val eDone = ClockStateStore.isEveningDoneToday(this)
        binding.dotHeroMorning.setBackgroundResource(if (mDone) R.drawable.dot_emerald else R.drawable.dot_muted)
        binding.tvHeroMorningTime.text = if (mDone) ClockStateStore.getMorningTimeText(this) else "待检测"
        binding.tvHeroMorningTime.setTextColor(
            ContextCompat.getColor(this, if (mDone) R.color.brand_emerald else R.color.text_primary)
        )
        binding.dotHeroEvening.setBackgroundResource(if (eDone) R.drawable.dot_emerald else R.drawable.dot_muted)
        binding.tvHeroEveningTime.text = if (eDone) ClockStateStore.getEveningTimeText(this) else "待检测"
        binding.tvHeroEveningTime.setTextColor(
            ContextCompat.getColor(this, if (eDone) R.color.brand_emerald else R.color.text_primary)
        )

        val monthTotal = currentYearMonth.lengthOfMonth()
        val firstDay = currentYearMonth.atDay(1)
        val offset = firstDay.dayOfWeek.value % 7
        val cells = ArrayList<DayInfo?>(offset + monthTotal)
        repeat(offset) { cells.add(null) }
        var monthWork = 0
        for (d in 1..monthTotal) {
            val info = CalendarRepository.resolveDayInfo(currentYearMonth.atDay(d), yearCal)
            if (info.isEffectiveWorkingDay) monthWork++
            cells.add(info)
        }
        binding.tvMonthWorkBadge.text = "本月工作 ${monthWork}/${monthTotal} 天"

        val history = PunchHistoryStore.getAll(this)
        dayAdapter.submit(cells, selectedDate, history)

        // 选中日期详情
        val selInfo = if (selectedDate.year == currentYearMonth.year) {
            CalendarRepository.resolveDayInfo(selectedDate, yearCal)
        } else {
            repo.getDayInfo(selectedDate)
        }
        val lunar = LunarCalendar.fromSolar(selectedDate)
        binding.tvSelectedDateTitle.text =
            "${selectedDate.year}年${selectedDate.monthValue}月${selectedDate.dayOfMonth}日 ${WidgetRenderHelper.weekdayCn(selectedDate)}"
        binding.tvSelectedDateLunar.text = lunar?.let { "农历${it.fullLabel()}" } ?: ""

        val (badgeBg, badgeColorRes) = WidgetRenderHelper.badgeStyleRes(selInfo)
        binding.tvSelectedDateStatus.text = selInfo.displayLabel
        binding.tvSelectedDateStatus.setBackgroundResource(badgeBg)
        binding.tvSelectedDateStatus.setTextColor(ContextCompat.getColor(this, badgeColorRes))

        val noteParts = ArrayList<String>()
        if (selInfo.note.isNotBlank()) noteParts.add(selInfo.note)
        if (selInfo.leaveType != LeaveType.NONE) noteParts.add("请假：${selInfo.leaveType.label}（闹钟已跳过）")
        if (selInfo.overtimeHours > 0f) noteParts.add("加班：${String.format(Locale.US, "%.1f", selInfo.overtimeHours)} 小时")
        binding.tvSelectedDateNote.text = if (noteParts.isEmpty()) {
            if (selInfo.isEffectiveWorkingDay) "正常出勤日" else "休息日"
        } else {
            noteParts.joinToString(" · ")
        }

        val selPunch = history[selectedDate.toString()] ?: PunchHistoryStore.DailyPunch()
        val pm = selPunch.morningTime.ifBlank { "--:--" }
        val pe = selPunch.eveningTime.ifBlank { "--:--" }
        val hrs = selPunch.workHoursOrNull()?.let { "（${String.format(Locale.US, "%.1f", it)}h）" } ?: ""
        binding.tvSelectedDatePunch.text = "当日打卡：上班 $pm  ·  下班 $pe$hrs"
        refreshCalendarTodoLinkage()
    }

    private fun refreshCalendarTodoLinkage() {
        val today = LocalDate.now()
        val isWorkday = TodoRecurrenceEngine.workdayPredicate(repo)
        val activeTodos = TodoMemoStore.getInstance(applicationContext).getActiveItems()
        val todoDates = TodoRecurrenceEngine.computeTodoDatesInMonth(
            items = activeTodos,
            yearMonth = currentYearMonth,
            isWorkday = isWorkday,
            today = today,
            onlyIncomplete = true,
            includeOverdueRolloverOnToday = true
        )
        dayAdapter.updateTodoDates(todoDates)
        updateSelectedDateTodoSummary(selectedDate, activeTodos, isWorkday, today)
    }

    private fun updateSelectedDateTodoSummary(
        date: LocalDate,
        activeTodos: List<com.nsj.workcalendar.guard.todo.TodoMemoItem> =
            TodoMemoStore.getInstance(applicationContext).getActiveItems(),
        isWorkday: (LocalDate) -> Boolean = TodoRecurrenceEngine.workdayPredicate(repo),
        today: LocalDate = LocalDate.now()
    ) {
        val entries = TodoRecurrenceEngine.buildDailyEntries(
            items = activeTodos,
            queryDate = date,
            isWorkday = isWorkday,
            today = today
        )
        val pending = entries.filter { !it.isCompleted }
        val doneCount = entries.size - pending.size

        binding.tvSelectedDateTodo.text = when {
            pending.isNotEmpty() -> {
                val first = pending.first()
                val overduePrefix = if (first.overdueDays > 0) "[逾${first.overdueDays}天] " else ""
                val extra = if (pending.size > 1) " 等 ${pending.size} 项未完成" else ""
                "当日待办：$overduePrefix${first.item.title}$extra"
            }
            doneCount > 0 -> "当日待办：全部 $doneCount 项已完成"
            else -> "当日待办：暂无待办"
        }
    }

    private fun showMonthStatsDialog() {
        val db = DialogMonthStatsBinding.inflate(LayoutInflater.from(this))
        val cal = repo.getYearCalendar(currentYearMonth.year)
        val history = PunchHistoryStore.getAll(this)
        val stats = PunchHistoryStore.computeMonthStats(currentYearMonth, cal, history)

        db.tvStatsSubtitle.text =
            "${currentYearMonth.year}年${currentYearMonth.monthValue}月 · 应出勤 ${stats.scheduledWorkDays} 天"
        db.tvStatWorkDays.text = "${stats.scheduledWorkDays} 天"
        db.tvStatFullPunch.text = "${stats.fullPunchDays} 天"
        db.tvStatMissed.text = "${stats.missedPunchCount} 次"
        db.tvStatHours.text = String.format(Locale.US, "%.1f h", stats.totalWorkHours)
        db.tvStatOvertime.text = String.format(Locale.US, "%.1f h", stats.totalOvertimeHours)
        db.tvStatLeave.text = "${stats.leaveDays} 天"
        db.tvStatStreaks.text = "最长连班 ${stats.maxWorkStreak} 天  ·  最长连休 ${stats.maxRestStreak} 天"

        // 分段进度条权重
        val total = currentYearMonth.lengthOfMonth().coerceAtLeast(1)
        val fullW = stats.fullPunchDays.toFloat()
        val leaveW = stats.leaveDays.toFloat()
        val missedW = (stats.missedPunchCount / 2f).coerceAtMost((total - fullW - leaveW).coerceAtLeast(0f))
        val restW = (total - fullW - leaveW - missedW).coerceAtLeast(0.5f)
        setBarWeight(db.barSegFull, fullW)
        setBarWeight(db.barSegLeave, leaveW)
        setBarWeight(db.barSegMissed, missedW)
        setBarWeight(db.barSegRest, restW)

        // 全年年假余额 + 发薪日设置入口
        val annualBal = WorkLifeAnalytics.computeAnnualLeaveBalance(
            cal,
            WorkLifeAnalytics.getAnnualLeaveQuota(this)
        )
        db.tvStatAnnualBalance.text =
            "${currentYearMonth.year}年年假剩余 ${annualBal.remainingDays} / ${annualBal.totalDays} 天（已用 ${annualBal.usedDays} 天）"

        // 加班费参考估算渲染
        fun bindOvertimeEstimate() {
            val cfg = WorkLifeAnalytics.getOvertimePayConfig(this)
            if (!cfg.isConfigured) {
                db.btnConfigOvertimePay.text = "设置薪资"
                db.tvOvertimePaySummary.text = "填写参考月薪或时薪，自动按 1.5×/2×/3× 估算"
                db.tvOvertimePayBreakdown.visibility = View.GONE
            } else {
                val est = WorkLifeAnalytics.computeOvertimePay(currentYearMonth, cal, cfg)
                db.btnConfigOvertimePay.text = "修改参数"
                db.tvOvertimePaySummary.text = String.format(
                    Locale.US,
                    "本月参考加班费：¥%.2f（时薪约 ¥%.1f）",
                    est.estimatedPay,
                    est.effectiveHourlyRate
                )
                db.tvOvertimePayBreakdown.visibility = View.VISIBLE
                db.tvOvertimePayBreakdown.text = String.format(
                    Locale.US,
                    "平日 %.1fh(%.1f×) · 休息日 %.1fh(%.1f×) · 法定假 %.1fh(%.1f×)",
                    est.weekdayHours, cfg.weekdayMultiplier,
                    est.restDayHours, cfg.restDayMultiplier,
                    est.statutoryHours, cfg.statutoryMultiplier
                )
            }
        }
        bindOvertimeEstimate()

        val sheet = showModernSheet(
            title = "月度考勤统计",
            contentView = db.root,
            primaryText = "完成"
        )

        db.btnConfigPersonal.setOnClickListener {
            sheet.dismiss()
            showPersonalSettingsDialog()
        }
        db.btnConfigOvertimePay.setOnClickListener {
            showOvertimePayConfigDialog { bindOvertimeEstimate() }
        }
    }

    private fun showYearOverviewDialog() {
        val db = DialogYearOverviewBinding.inflate(LayoutInflater.from(this))
        val year = currentYearMonth.year
        val cal = repo.getYearCalendar(year)
        val (workDays, restDays) = repo.getYearStats(year)
        db.tvYearOverviewSummary.text = "${year}年 · 全年工作 ${workDays} 天 · 休息 ${restDays} 天（点击月份直达）"

        lateinit var sheet: BottomSheetDialog
        db.rvYearOverview.layoutManager = GridLayoutManager(this, 2)
        db.rvYearOverview.adapter = YearOverviewAdapter(year, cal) { chosenYm ->
            currentYearMonth = chosenYm
            selectedDate = chosenYm.atDay(1)
            refreshCalendarTab()
            sheet.dismiss()
        }

        sheet = showModernSheet(
            title = "${year}年 全年总览",
            contentView = db.root,
            primaryText = "关闭"
        )
    }

    private fun showPersonalSettingsDialog() {
        val db = DialogPersonalSettingsBinding.inflate(LayoutInflater.from(this))
        db.etPayDay.setText(WorkLifeAnalytics.getPayDayOfMonth(this).toString())
        db.etAnnualQuota.setText(WorkLifeAnalytics.getAnnualLeaveQuota(this).toString())

        showModernSheet(
            title = "发薪日与年假额度",
            contentView = db.root,
            primaryText = "保存",
            cancelText = "取消",
            hasInput = true,
            onPrimary = { sheet ->
                val payDay = db.etPayDay.text?.toString()?.trim()?.toIntOrNull() ?: 15
                val quota = db.etAnnualQuota.text?.toString()?.trim()?.toIntOrNull() ?: 5
                WorkLifeAnalytics.setPayDayOfMonth(this, payDay)
                WorkLifeAnalytics.setAnnualLeaveQuota(this, quota)
                lifecycleScope.launch(Dispatchers.IO) { WidgetUpdater.updateAll(this@MainActivity) }
                refreshCalendarTab()
                Toast.makeText(this, "已保存设置", Toast.LENGTH_SHORT).show()
                sheet.dismiss()
            }
        )
    }

    private fun showOvertimePayConfigDialog(onSaved: () -> Unit) {
        val cur = WorkLifeAnalytics.getOvertimePayConfig(this)
        val db = DialogOvertimePayBinding.inflate(LayoutInflater.from(this))
        if (cur.monthlySalary > 0) db.etOtMonthlySalary.setText(String.format(Locale.US, "%.0f", cur.monthlySalary))
        if (cur.directHourlyRate > 0) db.etOtDirectHourly.setText(String.format(Locale.US, "%.1f", cur.directHourlyRate))
        db.etOtMultWeekday.setText(String.format(Locale.US, "%.1f", cur.weekdayMultiplier))
        db.etOtMultRest.setText(String.format(Locale.US, "%.1f", cur.restDayMultiplier))
        db.etOtMultStat.setText(String.format(Locale.US, "%.1f", cur.statutoryMultiplier))

        showModernSheet(
            title = "加班费参考估算参数",
            contentView = db.root,
            primaryText = "保存",
            cancelText = "取消",
            hasInput = true,
            onPrimary = { sheet ->
                val cfg = WorkLifeAnalytics.OvertimePayConfig(
                    monthlySalary = db.etOtMonthlySalary.text?.toString()?.trim()?.toDoubleOrNull() ?: 0.0,
                    directHourlyRate = db.etOtDirectHourly.text?.toString()?.trim()?.toDoubleOrNull() ?: 0.0,
                    weekdayMultiplier = db.etOtMultWeekday.text?.toString()?.trim()?.toDoubleOrNull() ?: 1.5,
                    restDayMultiplier = db.etOtMultRest.text?.toString()?.trim()?.toDoubleOrNull() ?: 2.0,
                    statutoryMultiplier = db.etOtMultStat.text?.toString()?.trim()?.toDoubleOrNull() ?: 3.0
                )
                WorkLifeAnalytics.saveOvertimePayConfig(this, cfg)
                onSaved()
                sheet.dismiss()
            }
        )
    }

    private fun showBatchMarkDialog() {
        val db = DialogBatchMarkBinding.inflate(LayoutInflater.from(this))
        var startDate = selectedDate
        var endDate = selectedDate.plusDays(2)
        db.tvBatchStartDate.text = startDate.toString()
        db.tvBatchEndDate.text = endDate.toString()

        db.btnBatchStart.setOnClickListener {
            showModernDatePicker("选择开始日期", startDate) { picked ->
                startDate = picked
                if (endDate.isBefore(startDate)) endDate = startDate
                db.tvBatchStartDate.text = startDate.toString()
                db.tvBatchEndDate.text = endDate.toString()
            }
        }
        db.btnBatchEnd.setOnClickListener {
            showModernDatePicker("选择结束日期", endDate) { picked ->
                endDate = picked
                if (endDate.isBefore(startDate)) startDate = endDate
                db.tvBatchStartDate.text = startDate.toString()
                db.tvBatchEndDate.text = endDate.toString()
            }
        }

        val dayTypes = DayType.entries
        val dayTypeLabels = dayTypes.map { it.label }
        var selectedDayTypeIndex = 0
        db.tvBatchDayType.text = dayTypeLabels[selectedDayTypeIndex]
        db.spBatchDayType.setOnClickListener {
            ModernOptionPicker.show(this, "选择班休类型", dayTypeLabels, selectedDayTypeIndex) { idx ->
                selectedDayTypeIndex = idx.coerceIn(0, dayTypes.lastIndex)
                db.tvBatchDayType.text = dayTypeLabels[selectedDayTypeIndex]
            }
        }

        val leaveTypes = LeaveType.entries
        val leaveTypeLabels = leaveTypes.map { it.label }
        var selectedLeaveTypeIndex = 0
        db.tvBatchLeaveType.text = leaveTypeLabels[selectedLeaveTypeIndex]
        db.spBatchLeaveType.setOnClickListener {
            ModernOptionPicker.show(this, "选择请假标记", leaveTypeLabels, selectedLeaveTypeIndex) { idx ->
                selectedLeaveTypeIndex = idx.coerceIn(0, leaveTypes.lastIndex)
                db.tvBatchLeaveType.text = leaveTypeLabels[selectedLeaveTypeIndex]
            }
        }

        showModernSheet(
            title = "区间批量标记",
            contentView = db.root,
            primaryText = "应用",
            cancelText = "取消",
            hasInput = true,
            onPrimary = { sheet ->
                val chosenType = dayTypes[selectedDayTypeIndex]
                val chosenLeave = leaveTypes[selectedLeaveTypeIndex]
                val note = db.etBatchNote.text?.toString()?.trim().orEmpty()
                val count = repo.batchUpdateRange(startDate, endDate, chosenType, chosenLeave, note)
                scheduleAlarmsAndWidgetsAsync()
                refreshAllTabs()
                Toast.makeText(this, "已批量更新 $count 天并同步闹钟与小组件", Toast.LENGTH_SHORT).show()
                sheet.dismiss()
            }
        )
    }

    private fun setBarWeight(view: View, weight: Float) {
        val lp = view.layoutParams as LinearLayout.LayoutParams
        lp.weight = weight.coerceAtLeast(0f)
        view.layoutParams = lp
    }

    private fun showEditDayDialog(date: LocalDate) {
        val db = DialogDayEditBinding.inflate(LayoutInflater.from(this))
        val current = repo.getDayInfo(date)

        val dayTypes = DayType.entries
        val dayTypeLabels = dayTypes.map { it.label }
        var selectedDayTypeIndex = dayTypes.indexOf(current.type).coerceAtLeast(0)
        db.tvDayType.text = dayTypeLabels[selectedDayTypeIndex]
        db.spDayType.setOnClickListener {
            ModernOptionPicker.show(this, "选择班休类型", dayTypeLabels, selectedDayTypeIndex) { idx ->
                selectedDayTypeIndex = idx.coerceIn(0, dayTypes.lastIndex)
                db.tvDayType.text = dayTypeLabels[selectedDayTypeIndex]
            }
        }

        val leaveTypes = LeaveType.entries
        val leaveTypeLabels = leaveTypes.map { it.label }
        var selectedLeaveTypeIndex = leaveTypes.indexOf(current.leaveType).coerceAtLeast(0)
        db.tvLeaveType.text = leaveTypeLabels[selectedLeaveTypeIndex]
        db.spLeaveType.setOnClickListener {
            ModernOptionPicker.show(this, "选择请假类型", leaveTypeLabels, selectedLeaveTypeIndex) { idx ->
                selectedLeaveTypeIndex = idx.coerceIn(0, leaveTypes.lastIndex)
                db.tvLeaveType.text = leaveTypeLabels[selectedLeaveTypeIndex]
            }
        }

        if (current.overtimeHours > 0f) {
            db.etOvertimeHours.setText(String.format(Locale.US, "%.1f", current.overtimeHours))
        }
        db.etDayNote.setText(current.note)

        showModernSheet(
            title = "${date.monthValue}月${date.dayOfMonth}日 班休与请假",
            contentView = db.root,
            primaryText = "保存",
            cancelText = "取消",
            neutralText = "恢复默认",
            hasInput = true,
            onPrimary = { sheet ->
                val chosenType = dayTypes[selectedDayTypeIndex]
                val chosenLeave = leaveTypes[selectedLeaveTypeIndex]
                val ot = WorkLifeAnalytics.parseOvertimeHours(db.etOvertimeHours.text?.toString())
                val note = db.etDayNote.text?.toString()?.trim().orEmpty()
                repo.updateSingleDay(date, chosenType, note, chosenLeave, ot)
                scheduleAlarmsAndWidgetsAsync()
                refreshAllTabs()
                Toast.makeText(this, "已保存并同步闹钟与小组件", Toast.LENGTH_SHORT).show()
                sheet.dismiss()
            },
            onNeutral = { sheet ->
                repo.clearSingleDayOverride(date)
                scheduleAlarmsAndWidgetsAsync()
                refreshAllTabs()
                Toast.makeText(this, "已恢复该日默认排班", Toast.LENGTH_SHORT).show()
                sheet.dismiss()
            }
        )
    }

    private fun quickSetSelectedDayType(targetType: DayType) {
        val date = selectedDate
        val current = repo.getDayInfo(date)
        val newLeave = if (targetType == DayType.WORKDAY) LeaveType.NONE else current.leaveType
        val newNote = when (targetType) {
            DayType.WORKDAY -> if (current.note == "手动设为放假") "" else current.note
            DayType.REST_DAY -> current.note.ifBlank { "手动设为放假" }
            else -> current.note
        }
        repo.updateSingleDay(date, targetType, newNote, newLeave, current.overtimeHours)
        scheduleAlarmsAndWidgetsAsync()
        refreshAllTabs()
        val label = if (targetType == DayType.WORKDAY) "工作日" else "放假"
        Toast.makeText(this, "已将 ${date.monthValue}月${date.dayOfMonth}日 设为${label}，已同步闹钟与小组件", Toast.LENGTH_SHORT).show()
    }

    private fun showYearMonthPickerDialog() {
        val db = DialogYearMonthPickerBinding.inflate(LayoutInflater.from(this))
        var chosenYear = currentYearMonth.year
        val configuredYears = repo.getAllCalendars().keys
        val years = (2020..2035).toList()
        val density = resources.displayMetrics.density
        val padH = (6 * density).toInt()
        val marginPx = (4 * density).toInt()
        val itemH = (38 * density).toInt()

        lateinit var sheet: BottomSheetDialog

        fun renderYearGrid() {
            db.glYears.removeAllViews()
            db.tvPickerMonthHint.text = "${chosenYear}年 · 选择月份（点击任意月份立即跳转）"
            for (y in years) {
                val selected = y == chosenYear
                val hasCfg = configuredYears.contains(y)
                val tv = TextView(this).apply {
                    text = if (hasCfg) "${y}•" else y.toString()
                    gravity = android.view.Gravity.CENTER
                    textSize = 13f
                    setTypeface(null, if (selected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                    setTextColor(
                        ContextCompat.getColor(
                            context,
                            if (selected) R.color.brand_primary else R.color.text_primary
                        )
                    )
                    setBackgroundResource(if (selected) R.drawable.bg_tile_compact_primary else R.drawable.bg_tile_compact)
                    setPadding(padH, 0, padH, 0)
                    setOnClickListener {
                        chosenYear = y
                        renderYearGrid()
                    }
                }
                val lp = GridLayout.LayoutParams().apply {
                    width = 0
                    height = itemH
                    columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                    setMargins(marginPx, marginPx, marginPx, marginPx)
                }
                db.glYears.addView(tv, lp)
            }
        }

        fun renderMonthGrid() {
            db.glMonths.removeAllViews()
            for (mVal in 1..12) {
                val isCurrent = chosenYear == currentYearMonth.year && mVal == currentYearMonth.monthValue
                val tv = TextView(this).apply {
                    text = "${mVal}月"
                    gravity = android.view.Gravity.CENTER
                    textSize = 13f
                    setTypeface(null, if (isCurrent) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                    setTextColor(
                        ContextCompat.getColor(
                            context,
                            if (isCurrent) R.color.brand_primary else R.color.text_primary
                        )
                    )
                    setBackgroundResource(if (isCurrent) R.drawable.bg_tile_compact_primary else R.drawable.bg_tile_compact)
                    setOnClickListener {
                        currentYearMonth = YearMonth.of(chosenYear, mVal)
                        selectedDate = currentYearMonth.atDay(1)
                        refreshCalendarTab()
                        sheet.dismiss()
                    }
                }
                val lp = GridLayout.LayoutParams().apply {
                    width = 0
                    height = itemH
                    columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                    setMargins(marginPx, marginPx, marginPx, marginPx)
                }
                db.glMonths.addView(tv, lp)
            }
        }

        renderYearGrid()
        renderMonthGrid()

        sheet = showModernSheet(
            title = "选择年份与月份",
            contentView = db.root,
            primaryText = "跳到所选年份",
            cancelText = "取消",
            onPrimary = { s ->
                currentYearMonth = YearMonth.of(chosenYear, currentYearMonth.monthValue)
                selectedDate = currentYearMonth.atDay(1)
                refreshCalendarTab()
                s.dismiss()
            }
        )

        db.btnPickerJumpToday.setOnClickListener {
            selectedDate = LocalDate.now()
            currentYearMonth = YearMonth.from(selectedDate)
            refreshCalendarTab()
            sheet.dismiss()
        }
    }

    private fun showWidgetStyleDialog() {
        val db = DialogWidgetStyleBinding.inflate(LayoutInflater.from(this))
        var chosenPercent = WidgetStylePrefs.getBgOpacityPercent(this)

        val presetButtons = listOf(
            db.btnPreset0 to 0,
            db.btnPreset35 to 35,
            db.btnPreset65 to 65,
            db.btnPreset85 to 85,
            db.btnPreset100 to 100
        )

        fun updatePreview(percent: Int) {
            chosenPercent = WidgetStylePrefs.clampOpacityPercent(percent)
            db.tvOpacityValue.text = "${chosenPercent}%"
            db.ivPreviewBgFill.imageAlpha = WidgetStylePrefs.opacityPercentToAlpha(chosenPercent)
            db.ivPreviewBgBorder.imageAlpha = WidgetStylePrefs.borderAlphaForOpacity(chosenPercent)
            for ((btn, pVal) in presetButtons) {
                val active = pVal == chosenPercent
                btn.setBackgroundResource(if (active) R.drawable.bg_tile_compact_primary else R.drawable.bg_tile_compact)
                btn.setTextColor(
                    ContextCompat.getColor(
                        this,
                        if (active) R.color.brand_primary else R.color.text_primary
                    )
                )
            }
        }

        db.sbWidgetOpacity.progress = chosenPercent
        updatePreview(chosenPercent)

        db.sbWidgetOpacity.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                updatePreview(progress)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        for ((btn, pVal) in presetButtons) {
            btn.setOnClickListener {
                db.sbWidgetOpacity.progress = pVal
                updatePreview(pVal)
            }
        }

        showModernSheet(
            title = "桌面日历小组件样式",
            contentView = db.root,
            primaryText = "应用到桌面小组件",
            cancelText = "取消",
            onPrimary = { sheet ->
                WidgetStylePrefs.setBgOpacityPercent(this, chosenPercent)
                lifecycleScope.launch(Dispatchers.IO) { WidgetUpdater.updateAll(this@MainActivity) }
                Toast.makeText(this, "已应用 ${chosenPercent}% 背景不透明度并刷新桌面小组件", Toast.LENGTH_SHORT).show()
                sheet.dismiss()
            }
        )
    }

    private fun showEditPunchDialog(date: LocalDate) {
        val rec = PunchHistoryStore.getForDate(this, date)
        val items = arrayOf(
            "设置上班打卡时间（当前：${rec.morningTime.ifBlank { "未记录" }}）",
            "设置下班打卡时间（当前：${rec.eveningTime.ifBlank { "未记录" }}）",
            "清空当日打卡记录"
        )
        modernDialogBuilder()
            .setTitle("${date.monthValue}月${date.dayOfMonth}日 打卡记录")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        val (defH, defM) = ClockStateStore.getShiftStart(this)
                        showModernTimePicker("设置上班打卡时间", defH, defM) { h, m ->
                            val t = ClockStateStore.formatHHmm(h, m)
                            PunchHistoryStore.saveForDate(this, date, t, rec.eveningTime)
                            if (date == LocalDate.now()) {
                                ClockStateStore.syncTodayFromHistory(this)
                                GuardAlarmReceiver.cancelSnooze(this)
                                ClockStateStore.saveDebugLog(this, "手动补记上班打卡（$t）")
                            }
                            lifecycleScope.launch(Dispatchers.IO) { WidgetUpdater.updateAll(this@MainActivity) }
                            refreshAllTabs()
                        }
                    }

                    1 -> {
                        val (defH, defM) = ClockStateStore.getShiftEnd(this)
                        showModernTimePicker("设置下班打卡时间", defH, defM) { h, m ->
                            val t = ClockStateStore.formatHHmm(h, m)
                            PunchHistoryStore.saveForDate(this, date, rec.morningTime, t)
                            if (date == LocalDate.now()) {
                                ClockStateStore.syncTodayFromHistory(this)
                                GuardAlarmReceiver.cancelSnooze(this)
                                GuardAlarmReceiver.cancelOvertimeDefer(this)
                                ClockStateStore.saveDebugLog(this, "手动补记下班打卡（$t）")
                            }
                            lifecycleScope.launch(Dispatchers.IO) { WidgetUpdater.updateAll(this@MainActivity) }
                            refreshAllTabs()
                        }
                    }

                    2 -> {
                        PunchHistoryStore.saveForDate(this, date, "", "")
                        if (date == LocalDate.now()) {
                            ClockStateStore.syncTodayFromHistory(this)
                            ClockStateStore.saveDebugLog(this, "已清空今日打卡记录")
                        }
                        lifecycleScope.launch(Dispatchers.IO) { WidgetUpdater.updateAll(this@MainActivity) }
                        refreshAllTabs()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ==================== TAB 2: 闹钟 ====================

    private fun setupAlarmTab() {
        alarmAdapter = AlarmListAdapter(
            onToggle = { alarm, enabled ->
                repo.upsertAlarm(alarm.copy(enabled = enabled))
                scheduleAlarmsAndWidgetsAsync()
                refreshAllTabs()
            },
            onEdit = { alarm -> showAlarmEditDialog(alarm) },
            onDelete = { alarm ->
                repo.deleteAlarm(alarm.id)
                WorkAlarmScheduler.cancelAlarm(this, alarm.id)
                scheduleAlarmsAndWidgetsAsync()
                refreshAllTabs()
            }
        )
        binding.rvAlarmList.layoutManager = LinearLayoutManager(this)
        binding.rvAlarmList.adapter = alarmAdapter

        binding.fabAddAlarm.setOnClickListener { showAlarmEditDialog(null) }
        binding.btnGrantAlarmPerm.setOnClickListener { openExactAlarmSettings() }
        binding.llAlarmGuardHint.setOnClickListener {
            binding.bottomNav.selectedItemId = R.id.nav_guard
        }
    }

    private fun refreshAlarmTab() {
        alarmAdapter.submit(repo.getAlarms())
        binding.tvAlarmBannerSummary.text = repo.getNextAlarmSummary()

        val needPerm = !WorkAlarmScheduler.canScheduleExact(this) ||
            !WorkAlarmScheduler.canUseFullScreenIntent(this) ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
        binding.cardPermissionWarning.visibility = if (needPerm) View.VISIBLE else View.GONE
    }

    private fun launchRingtonePicker(currentUriStr: String, onPicked: (String, String) -> Unit) {
        ringtonePickerCallback = onPicked
        val existingUri: Uri? = currentUriStr.takeIf { it.isNotBlank() }?.let {
            try { Uri.parse(it) } catch (_: Exception) { null }
        } ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        val intent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
            putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
            putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "选择闹钟铃声")
            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
            putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, existingUri)
        }
        try {
            ringtonePickerLauncher.launch(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "当前系统未提供铃声选择器", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showAlarmEditDialog(existing: WorkAlarm?) {
        val db = DialogAlarmEditBinding.inflate(LayoutInflater.from(this))
        db.tpAlarmTime.setIs24HourView(true)
        db.tpAlarmTime.hour = existing?.hour ?: 7
        db.tpAlarmTime.minute = existing?.minute ?: 0
        db.etAlarmLabel.setText(existing?.label ?: "工作日起床")
        db.swAlarmVibrate.isChecked = existing?.vibrate ?: true
        db.swAlarmFadeIn.isChecked = existing?.fadeIn ?: true

        var pickedRingtoneUri = existing?.ringtoneUri.orEmpty()
        var pickedRingtoneTitle = existing?.ringtoneTitle.orEmpty()
        db.tvAlarmRingtoneName.text = pickedRingtoneTitle.ifBlank { "系统默认闹钟铃声" }
        db.btnPickAlarmRingtone.setOnClickListener {
            launchRingtonePicker(pickedRingtoneUri) { uri, title ->
                pickedRingtoneUri = uri
                pickedRingtoneTitle = if (uri.isBlank()) "" else title
                db.tvAlarmRingtoneName.text = title.ifBlank { "系统默认闹钟铃声" }
            }
        }

        val modes = AlarmRepeatMode.entries
        val modeLabels = modes.map { it.label }
        var selectedModeIndex = modes.indexOf(existing?.repeatMode ?: AlarmRepeatMode.WORKDAYS_ONLY).coerceAtLeast(0)
        db.tvRepeatMode.text = modeLabels[selectedModeIndex]
        db.spRepeatMode.setOnClickListener {
            ModernOptionPicker.show(this, "选择重复规则", modeLabels, selectedModeIndex) { idx ->
                selectedModeIndex = idx.coerceIn(0, modes.lastIndex)
                db.tvRepeatMode.text = modeLabels[selectedModeIndex]
            }
        }

        showModernSheet(
            title = if (existing == null) "新建工作日闹钟" else "编辑工作日闹钟",
            contentView = db.root,
            primaryText = "保存",
            cancelText = "取消",
            hasInput = true,
            onPrimary = { sheet ->
                val updated = WorkAlarm(
                    id = existing?.id ?: 0,
                    hour = db.tpAlarmTime.hour,
                    minute = db.tpAlarmTime.minute,
                    label = db.etAlarmLabel.text?.toString()?.trim().orEmpty().ifBlank { "工作日闹钟" },
                    enabled = existing?.enabled ?: true,
                    repeatMode = modes[selectedModeIndex],
                    vibrate = db.swAlarmVibrate.isChecked,
                    fadeIn = db.swAlarmFadeIn.isChecked,
                    ringtoneUri = pickedRingtoneUri,
                    ringtoneTitle = pickedRingtoneTitle
                )
                repo.upsertAlarm(updated)
                scheduleAlarmsAndWidgetsAsync()
                refreshAllTabs()
                sheet.dismiss()
            }
        )
    }

    // ==================== TAB 3: 打卡 ====================

    private fun setupGuardTab() {
        binding.btnOvertime.setOnClickListener { chooseOvertime() }
        binding.btnMissing.setOnClickListener { showMissingPunches() }
        binding.btnManualMarkDone.setOnClickListener { showManualMarkDialog() }
        binding.llTimelineMorning.setOnClickListener { showEditPunchDialog(LocalDate.now()) }
        binding.llTimelineEvening.setOnClickListener { showEditPunchDialog(LocalDate.now()) }
        binding.tvOvertimeDeferBanner.setOnClickListener {
            GuardAlarmReceiver.cancelOvertimeDefer(this)
            GuardAlarmReceiver.scheduleAllAlarms(this)
            ClockStateStore.saveDebugLog(this, "已取消加班推后，恢复原定下班提醒")
            refreshGuardTab()
            Toast.makeText(this, "已取消加班推后，恢复原定下班提醒", Toast.LENGTH_SHORT).show()
        }
        binding.btnResetToday.setOnClickListener {
            ClockStateStore.resetTodayStatus(this)
            ClockStateStore.saveDebugLog(this, "已手动重置今日打卡状态")
            refreshAllTabs()
            Toast.makeText(this, "已重置今日状态", Toast.LENGTH_SHORT).show()
        }

        binding.btnModeUsageStats.setOnClickListener {
            ClockStateStore.setDetectionMode(this, ClockStateStore.MODE_USAGE_STATS)
            refreshGuardTab()
        }
        binding.btnModeAccessibility.setOnClickListener {
            ClockStateStore.setDetectionMode(this, ClockStateStore.MODE_ACCESSIBILITY)
            refreshGuardTab()
        }
        binding.btnUsageStats.setOnClickListener {
            safeStartActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }
        binding.btnAccessibility.setOnClickListener {
            safeStartActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        binding.btnOverlay.setOnClickListener {
            safeStartActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
        }
        binding.btnBattery.setOnClickListener {
            safeStartActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
        binding.btnExactAlarm.setOnClickListener { openExactAlarmSettings() }
        binding.btnPickApp.setOnClickListener { showTargetAppPicker() }

        binding.btnSetShiftStart.setOnClickListener {
            val (h, m) = ClockStateStore.getShiftStart(this)
            showModernTimePicker("设置上班时间", h, m) { nh, nm ->
                ClockStateStore.setShiftStart(this, nh, nm)
                refreshAllTabs()
            }
        }
        binding.btnSetMorningAlarm.setOnClickListener {
            val (h, m) = ClockStateStore.getMorningAlarm(this)
            showModernTimePicker("设置上班提醒", h, m) { nh, nm ->
                ClockStateStore.setMorningAlarm(this, nh, nm)
                GuardAlarmReceiver.scheduleAllAlarms(this)
                refreshGuardTab()
            }
        }
        binding.btnSetShiftEnd.setOnClickListener {
            val (h, m) = ClockStateStore.getShiftEnd(this)
            showModernTimePicker("设置下班时间", h, m) { nh, nm ->
                ClockStateStore.setShiftEnd(this, nh, nm)
                refreshAllTabs()
            }
        }
        binding.btnSetEveningAlarm.setOnClickListener {
            val (h, m) = ClockStateStore.getEveningAlarm(this)
            showModernTimePicker("设置下班提醒", h, m) { nh, nm ->
                ClockStateStore.setEveningAlarm(this, nh, nm)
                GuardAlarmReceiver.scheduleAllAlarms(this)
                refreshGuardTab()
            }
        }

        // 可调上下班检测时段
        binding.btnMorningDetectStart.setOnClickListener {
            val (h, m) = ClockStateStore.getMorningDetectStart(this)
            showModernTimePicker("上班检测开始时间", h, m) { nh, nm ->
                val (eh, em) = ClockStateStore.getMorningDetectEnd(this)
                if (nh * 60 + nm >= eh * 60 + em) {
                    Toast.makeText(this, "开始时间须早于结束时间", Toast.LENGTH_SHORT).show()
                    return@showModernTimePicker
                }
                ClockStateStore.setMorningDetectStart(this, nh, nm)
                refreshGuardTab()
            }
        }
        binding.btnMorningDetectEnd.setOnClickListener {
            val (h, m) = ClockStateStore.getMorningDetectEnd(this)
            showModernTimePicker("上班检测结束时间", h, m) { nh, nm ->
                val (sh, sm) = ClockStateStore.getMorningDetectStart(this)
                if (nh * 60 + nm <= sh * 60 + sm) {
                    Toast.makeText(this, "结束时间须晚于开始时间", Toast.LENGTH_SHORT).show()
                    return@showModernTimePicker
                }
                ClockStateStore.setMorningDetectEnd(this, nh, nm)
                refreshGuardTab()
            }
        }
        binding.btnEveningDetectStart.setOnClickListener {
            val (h, m) = ClockStateStore.getEveningDetectStart(this)
            showModernTimePicker("下班检测开始时间", h, m) { nh, nm ->
                val (eh, em) = ClockStateStore.getEveningDetectEnd(this)
                if (nh * 60 + nm >= eh * 60 + em) {
                    Toast.makeText(this, "开始时间须早于结束时间", Toast.LENGTH_SHORT).show()
                    return@showModernTimePicker
                }
                ClockStateStore.setEveningDetectStart(this, nh, nm)
                refreshGuardTab()
            }
        }
        binding.btnEveningDetectEnd.setOnClickListener {
            val (h, m) = ClockStateStore.getEveningDetectEnd(this)
            showModernTimePicker("下班检测结束时间", h, m) { nh, nm ->
                val (sh, sm) = ClockStateStore.getEveningDetectStart(this)
                if (nh * 60 + nm <= sh * 60 + sm) {
                    Toast.makeText(this, "结束时间须晚于开始时间", Toast.LENGTH_SHORT).show()
                    return@showModernTimePicker
                }
                ClockStateStore.setEveningDetectEnd(this, nh, nm)
                refreshGuardTab()
            }
        }

        binding.swEveningEnabled.setOnCheckedChangeListener { _, isChecked ->
            if (isRefreshingGuardUi) return@setOnCheckedChangeListener
            ClockStateStore.setEveningEnabled(this, isChecked)
            GuardAlarmReceiver.scheduleAllAlarms(this)
        }
        binding.swUnlockAutoCheck.setOnCheckedChangeListener { _, isChecked ->
            if (isRefreshingGuardUi) return@setOnCheckedChangeListener
            ClockStateStore.setUnlockAutoCheckEnabled(this, isChecked)
            if (isChecked) MonitorService.ensureRunning(this)
        }
        binding.swWorkdaysOnly.setOnCheckedChangeListener { _, isChecked ->
            if (isRefreshingGuardUi) return@setOnCheckedChangeListener
            ClockStateStore.setWorkdaysOnly(this, isChecked)
            refreshGuardTab()
        }
        binding.swGuardFadeIn.setOnCheckedChangeListener { _, isChecked ->
            if (isRefreshingGuardUi) return@setOnCheckedChangeListener
            ClockStateStore.setGuardFadeInEnabled(this, isChecked)
        }
        binding.btnPickGuardRingtone.setOnClickListener {
            launchRingtonePicker(ClockStateStore.getGuardRingtoneUri(this)) { uri, title ->
                ClockStateStore.setGuardRingtone(this, uri, if (uri.isBlank()) "" else title)
                refreshGuardTab()
            }
        }

        binding.btnTestAlarm.setOnClickListener {
            GuardAlarmService.startAlarm(this, "test")
        }
    }

    private fun showManualMarkDialog() {
        modernDialogBuilder()
            .setTitle("手动标记今日打卡")
            .setItems(arrayOf("标记今日上班已打卡", "标记今日下班已打卡")) { _, which ->
                binding.root.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                val nowText = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
                GuardAlarmReceiver.cancelSnooze(this)
                if (which == 0) {
                    ClockStateStore.markMorningDoneToday(this, nowText)
                    ClockStateStore.saveDebugLog(this, "手动标记上班已打卡（$nowText）")
                    Toast.makeText(this, "已标记今日上班打卡完成（$nowText）", Toast.LENGTH_SHORT).show()
                } else {
                    GuardAlarmReceiver.cancelOvertimeDefer(this)
                    ClockStateStore.markEveningDoneToday(this, nowText)
                    ClockStateStore.saveDebugLog(this, "手动标记下班已打卡（$nowText）")
                    Toast.makeText(this, "已标记今日下班打卡完成（$nowText）", Toast.LENGTH_SHORT).show()
                }
                refreshAllTabs()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun chooseOvertime() {
        val activeUntil = ClockStateStore.getOvertimeDeferUntil(this)
        val hasActive = activeUntil > System.currentTimeMillis()
        val options = if (hasActive) {
            arrayOf("取消加班推后（恢复原时间）", "推后 1 小时", "推后 2 小时", "推后 3 小时")
        } else {
            arrayOf("推后 1 小时", "推后 2 小时", "推后 3 小时")
        }
        modernDialogBuilder()
            .setTitle("今天下班提醒推后")
            .setItems(options) { _, i ->
                if (hasActive && i == 0) {
                    GuardAlarmReceiver.cancelOvertimeDefer(this)
                    GuardAlarmReceiver.scheduleAllAlarms(this)
                    ClockStateStore.saveDebugLog(this, "已取消加班推后，恢复原定下班提醒")
                    refreshGuardTab()
                    Toast.makeText(this, "已取消加班推后，恢复原定下班提醒", Toast.LENGTH_SHORT).show()
                    return@setItems
                }
                val hours = if (hasActive) i else (i + 1)
                val (h, m) = ClockStateStore.getEveningAlarm(this)
                val alarm = LocalDate.now().atTime(h, m)
                    .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                val now = System.currentTimeMillis()
                val until = maxOf(now, alarm) + hours * 3_600_000L
                GuardAlarmReceiver.scheduleOvertimeDefer(this, until)
                val time = SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(until))
                ClockStateStore.saveDebugLog(this, "今天加班：下班提醒推后至 $time")
                refreshGuardTab()
                Toast.makeText(this, "今天下班提醒已改为 $time", Toast.LENGTH_LONG).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showMissingPunches() {
        lifecycleScope.launch {
            val lines = withContext(Dispatchers.IO) {
                val today = LocalDate.now()
                val installed = Instant.ofEpochMilli(packageManager.getPackageInfo(packageName, 0).firstInstallTime)
                    .atZone(ZoneId.systemDefault()).toLocalDate()
                var d = today.withDayOfMonth(1)
                if (installed.isAfter(d)) d = installed
                val yearCal = repo.getYearCalendar(today.year)
                val history = PunchHistoryStore.getAll(this@MainActivity)
                val result = mutableListOf<String>()
                while (d.isBefore(today)) {
                    val info = CalendarRepository.resolveDayInfo(d, yearCal)
                    if (WorkdayResolver.fromDayInfo(info, yearCal).isWorkday) {
                        val p = history[d.toString()] ?: PunchHistoryStore.DailyPunch()
                        val miss = listOfNotNull(
                            "上班".takeIf { p.morningTime.isBlank() },
                            "下班".takeIf { p.eveningTime.isBlank() }
                        )
                        if (miss.isNotEmpty()) {
                            result.add("${d.monthValue}月${d.dayOfMonth}日 缺${miss.joinToString("、")}")
                        }
                    }
                    d = d.plusDays(1)
                }
                result
            }
            modernDialogBuilder()
                .setTitle("本月漏打卡（请以 i人事 为准）")
                .setMessage(if (lines.isEmpty()) "安装以来本月没有发现缺卡记录" else lines.joinToString("\n"))
                .setPositiveButton("知道了", null)
                .show()
        }
    }

    private fun syncUsageStatsInBackground(showToast: Boolean = false) {
        if (isSyncingUsageAsync) return
        isSyncingUsageAsync = true
        lifecycleScope.launch {
            try {
                val beforeM = ClockStateStore.isMorningDoneToday(this@MainActivity)
                val beforeE = ClockStateStore.isEveningDoneToday(this@MainActivity)
                val msg = withContext(Dispatchers.IO) {
                    UsageStatsChecker.syncTodayStatus(this@MainActivity, saveLog = true)
                }
                val afterM = ClockStateStore.isMorningDoneToday(this@MainActivity)
                val afterE = ClockStateStore.isEveningDoneToday(this@MainActivity)
                val latestLog = ClockStateStore.getLastDebugLog(this@MainActivity)
                binding.tvDebugLog.text = if (latestLog.isBlank()) "暂无识别记录" else latestLog
                if (beforeM != afterM || beforeE != afterE || showToast) {
                    refreshAllTabs()
                }
                if (showToast) {
                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                }
            } finally {
                isSyncingUsageAsync = false
            }
        }
    }

    private fun refreshGuardTab() {
        val status = ClockStateStore.getTodayWorkdayStatus(this)
        val isActiveToday = !ClockStateStore.isWorkdaysOnly(this) || status.isWorkday
        val missing = GuardHealth.problems(this).size
        val guardHint = if (!isActiveToday) "今日免打扰" else if (missing > 0) "未就绪" else "守护中"
        binding.tvGuardCalendarStatus.text = "${status.label} · $guardHint"

        val isUsageMode = ClockStateStore.isUsageStatsMode(this)
        if (isUsageMode && isActiveToday) {
            syncUsageStatsInBackground(showToast = false)
        }

        val mDone = ClockStateStore.isMorningDoneToday(this)
        val eDone = ClockStateStore.isEveningDoneToday(this)
        val nowTime = LocalTime.now()
        val (sH, sM) = ClockStateStore.getShiftStart(this)
        val (eH, eM) = ClockStateStore.getShiftEnd(this)
        val shiftStartTime = LocalTime.of(sH, sM)
        val shiftEndTime = LocalTime.of(eH, eM)
        val morningOverdue = isActiveToday && !mDone && nowTime.isAfter(shiftStartTime)
        val eveningOverdue = isActiveToday && ClockStateStore.isEveningEnabled(this) && mDone && !eDone &&
            nowTime.isAfter(shiftEndTime.plusMinutes(15))

        val (heroTitle, heroColorRes) = when {
            !isActiveToday -> "今日休息 · 免打扰" to R.color.text_secondary
            !NotificationManagerCompat.from(this).areNotificationsEnabled() ->
                "未开启通知权限" to R.color.brand_rose
            missing > 0 -> "待配置 · 还差 $missing 项权限" to R.color.brand_amber
            mDone && eDone -> "守护中 · 今日全勤" to R.color.brand_emerald
            morningOverdue -> "上班卡未检测到" to if (nowTime.isAfter(shiftStartTime.plusMinutes(30))) R.color.brand_rose else R.color.brand_amber
            eveningOverdue -> "下班卡未检测到" to R.color.brand_amber
            mDone -> "已打上班卡 · 待下班" to R.color.text_primary
            else -> "守护中 · 等待上班打卡" to R.color.text_primary
        }
        binding.tvGuardHeroTitle.text = heroTitle
        binding.tvGuardHeroTitle.setTextColor(ContextCompat.getColor(this, heroColorRes))

        // 加班推后状态展示与一键取消入口（统一 14dp 圆角瓷砖）
        val deferUntil = ClockStateStore.getOvertimeDeferUntil(this)
        if (deferUntil > System.currentTimeMillis() && !eDone) {
            val deferStr = SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(deferUntil))
            binding.tvOvertimeDeferBanner.visibility = View.VISIBLE
            binding.tvOvertimeDeferBanner.text = "已推后下班提醒至 $deferStr（点此取消推后）"
            binding.btnOvertime.setBackgroundResource(R.drawable.bg_tile_amber)
            binding.tvOvertimeTitle.text = "已推后 $deferStr"
            binding.tvOvertimeTitle.setTextColor(ContextCompat.getColor(this, R.color.brand_amber))
            binding.tvOvertimeSub.text = "点击修改或取消"
        } else {
            binding.tvOvertimeDeferBanner.visibility = View.GONE
            binding.btnOvertime.setBackgroundResource(R.drawable.bg_tile_primary)
            binding.tvOvertimeTitle.text = "今天加班"
            binding.tvOvertimeTitle.setTextColor(ContextCompat.getColor(this, R.color.brand_primary))
            binding.tvOvertimeSub.text = "推后下班提醒"
        }

        // 双模式分段控件（同心圆角 14dp 轨道 + 10dp 滑块）
        binding.btnModeUsageStats.setBackgroundResource(if (isUsageMode) R.drawable.bg_segment_active else android.R.color.transparent)
        binding.btnModeUsageStats.setTextColor(ContextCompat.getColor(this, if (isUsageMode) R.color.segment_active_text else R.color.text_secondary))
        binding.btnModeAccessibility.setBackgroundResource(if (!isUsageMode) R.drawable.bg_segment_active else android.R.color.transparent)
        binding.btnModeAccessibility.setTextColor(ContextCompat.getColor(this, if (!isUsageMode) R.color.segment_active_text else R.color.text_secondary))
        binding.tvModeDesc.text = if (isUsageMode) {
            "主模式：在设定检测时段内打开 i人事 满 3 秒即自动标记已打卡，免无障碍、省电稳定。"
        } else {
            "备选模式：通过无障碍精准读取 i人事 考勤打卡时间轴，绝不联网、绝不自动打卡。"
        }
        binding.btnAccessibility.visibility = if (isUsageMode) View.GONE else View.VISIBLE
        binding.divPermAccessibility.visibility = if (isUsageMode) View.GONE else View.VISIBLE
        binding.btnOverlay.visibility = if (isUsageMode) View.GONE else View.VISIBLE
        binding.divPermOverlay.visibility = if (isUsageMode) View.GONE else View.VISIBLE
        binding.btnUsageStats.visibility = if (isUsageMode) View.VISIBLE else View.GONE
        binding.divPermUsageStats.visibility = if (isUsageMode) View.VISIBLE else View.GONE
        binding.swUnlockAutoCheck.visibility = if (isUsageMode) View.GONE else View.VISIBLE
        bindPermRow(binding.ivPermUsageStats, binding.tvPermUsageStatsState, UsageStatsChecker.hasUsageStatsPermission(this))

        // 横向双节点打卡时间轴
        binding.tvTimelineStartLabel.text = "上班 ${ClockStateStore.formatHHmm(sH, sM)}"
        binding.tvTimelineEndLabel.text = "下班 ${ClockStateStore.formatHHmm(eH, eM)}"
        binding.vTimelineMorningDot.setBackgroundResource(if (mDone) R.drawable.dot_emerald else R.drawable.dot_muted)
        binding.vTimelineEveningDot.setBackgroundResource(if (eDone) R.drawable.dot_emerald else R.drawable.dot_muted)
        binding.vTimelineBar.setBackgroundColor(
            ContextCompat.getColor(this, if (mDone) R.color.brand_emerald else R.color.divider)
        )

        binding.tvMorningStatus.text = if (mDone) ClockStateStore.getMorningTimeText(this) else "待检测"
        binding.tvMorningStatus.setTextColor(
            ContextCompat.getColor(this, if (mDone) R.color.brand_emerald else R.color.text_primary)
        )
        binding.tvEveningStatus.text = if (eDone) ClockStateStore.getEveningTimeText(this) else "待检测"
        binding.tvEveningStatus.setTextColor(
            ContextCompat.getColor(this, if (eDone) R.color.brand_emerald else R.color.text_primary)
        )

        if (!isUsageMode) {
            bindPermRow(binding.ivPermAccessibility, binding.tvPermAccessibilityState, isAccessibilityEnabled())
            bindPermRow(binding.ivPermOverlay, binding.tvPermOverlayState, Settings.canDrawOverlays(this))
        }
        bindPermRow(binding.ivPermBattery, binding.tvPermBatteryState, isIgnoringBatteryOptimizations())
        bindPermRow(
            binding.ivPermExact,
            binding.tvPermExactState,
            WorkAlarmScheduler.canScheduleExact(this) && WorkAlarmScheduler.canUseFullScreenIntent(this)
        )

        val targetPkg = ClockStateStore.getTargetPackage(this)
        val targetLabel = ClockStateStore.getTargetLabel(this)
        binding.tvTargetApp.text = if (targetPkg.isEmpty()) "目标软件：未选择" else "目标软件：$targetLabel"

        val (maH, maM) = ClockStateStore.getMorningAlarm(this)
        val (eaH, eaM) = ClockStateStore.getEveningAlarm(this)
        binding.tvShiftStart.text = ClockStateStore.formatHHmm(sH, sM)
        binding.tvMorningAlarm.text = ClockStateStore.formatHHmm(maH, maM)
        binding.tvShiftEnd.text = ClockStateStore.formatHHmm(eH, eM)
        binding.tvEveningAlarm.text = ClockStateStore.formatHHmm(eaH, eaM)

        val (mdsH, mdsM) = ClockStateStore.getMorningDetectStart(this)
        val (mdeH, mdeM) = ClockStateStore.getMorningDetectEnd(this)
        val (edsH, edsM) = ClockStateStore.getEveningDetectStart(this)
        val (edeH, edeM) = ClockStateStore.getEveningDetectEnd(this)
        binding.tvMorningDetectStart.text = ClockStateStore.formatHHmm(mdsH, mdsM)
        binding.tvMorningDetectEnd.text = ClockStateStore.formatHHmm(mdeH, mdeM)
        binding.tvEveningDetectStart.text = ClockStateStore.formatHHmm(edsH, edsM)
        binding.tvEveningDetectEnd.text = ClockStateStore.formatHHmm(edeH, edeM)

        isRefreshingGuardUi = true
        try {
            binding.swEveningEnabled.isChecked = ClockStateStore.isEveningEnabled(this)
            binding.swUnlockAutoCheck.isChecked = ClockStateStore.isUnlockAutoCheckEnabled(this)
            binding.swWorkdaysOnly.isChecked = ClockStateStore.isWorkdaysOnly(this)
            binding.swGuardFadeIn.isChecked = ClockStateStore.isGuardFadeInEnabled(this)
        } finally {
            isRefreshingGuardUi = false
        }
        binding.tvGuardRingtone.text = ClockStateStore.getGuardRingtoneTitle(this).ifBlank { "系统默认闹钟铃声" }

        val log = ClockStateStore.getLastDebugLog(this)
        binding.tvDebugLog.text = if (log.isBlank()) "暂无识别记录" else log
    }

    private fun bindPermRow(icon: ImageView, stateText: TextView, granted: Boolean) {
        icon.setImageResource(if (granted) R.drawable.ic_check_circle else R.drawable.ic_warning_circle)
        stateText.text = if (granted) "已开启" else "去开启"
        stateText.setTextColor(
            ContextCompat.getColor(this, if (granted) R.color.brand_emerald else R.color.brand_primary)
        )
    }

    private fun autoDetectIhrAppIfEmpty(): Boolean {
        if (ClockStateStore.getTargetPackage(this).isNotEmpty()) return false
        val apps = queryLaunchableApps()
        val matched = apps.firstOrNull { (label, pkg) ->
            label.contains("i人事", ignoreCase = true) ||
                label.contains("人事") ||
                pkg.lowercase().contains("irenshi") ||
                pkg.lowercase().contains("ihr")
        }
        if (matched != null) {
            ClockStateStore.setTargetApp(this, matched.second, matched.first)
            return true
        }
        return false
    }

    private fun showTargetAppPicker() {
        lifecycleScope.launch {
            val apps = withContext(Dispatchers.IO) { queryLaunchableApps() }
            if (apps.isEmpty()) {
                Toast.makeText(this@MainActivity, "未获取到应用列表，请检查权限", Toast.LENGTH_LONG).show()
                return@launch
            }
            val display = apps.map { "${it.first} (${it.second})" }.toTypedArray()
            modernDialogBuilder()
                .setTitle("选择 i人事 软件")
                .setItems(display) { _, which ->
                    val chosen = apps[which]
                    ClockStateStore.setTargetApp(this@MainActivity, chosen.second, chosen.first)
                    refreshGuardTab()
                    Toast.makeText(this@MainActivity, "已选择：${chosen.first}", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("取消", null)
                .show()
        }
    }

    private fun queryLaunchableApps(): List<Pair<String, String>> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = packageManager.queryIntentActivities(intent, 0)
        return resolved.map { ri ->
            val label = ri.loadLabel(packageManager)?.toString() ?: ri.activityInfo.packageName
            label to ri.activityInfo.packageName
        }.distinctBy { it.second }.sortedBy { it.first }
    }

    private fun isAccessibilityEnabled(): Boolean = try {
        val am = getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .any { it.resolveInfo?.serviceInfo?.packageName == packageName }
    } catch (_: Exception) {
        false
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun openExactAlarmSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !WorkAlarmScheduler.canScheduleExact(this)) {
            safeStartActivity(
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName"))
            )
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && !WorkAlarmScheduler.canUseFullScreenIntent(this)) {
            safeStartActivity(
                Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:$packageName"))
            )
            return
        }
        Toast.makeText(this, "精确闹钟与锁屏提醒已开启", Toast.LENGTH_SHORT).show()
    }

    private fun safeStartActivity(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            } catch (_: Exception) {
                Toast.makeText(this, "请前往系统设置手动开启", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // ==================== TAB 4: 导入与备份 ====================

    private fun setupImportTab() {
        binding.btnFillExample.setOnClickListener {
            binding.etOfflineYear.setText("2028")
            binding.etOfflineTitle.setText("NSJ 2028年工作日历")
            binding.etOfflineStatutory.setText("01/01, 01/25-01/28, 04/04, 05/01-05/02, 05/28, 10/01-10/03")
            binding.etOfflineSwaps.setText(
                "01/08→01/03\n01/22→01/31\n05/06→05/03\n09/24 补班"
            )
        }

        binding.btnOfflineParse.setOnClickListener {
            val year = binding.etOfflineYear.text?.toString()?.trim()?.toIntOrNull()
            if (year == null || year !in 2020..2099) {
                Toast.makeText(this, "请输入有效年份（如 2028）", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val title = binding.etOfflineTitle.text?.toString()?.trim().orEmpty()
            val statutory = binding.etOfflineStatutory.text?.toString().orEmpty()
            val rules = binding.etOfflineSwaps.text?.toString().orEmpty()

            val (cal, summary) = TextRuleParser.parse(year, title, rules, statutory)
            pendingParsedCalendar = cal
            binding.tvImportResult.text = summary
            binding.cardImportPreview.visibility = View.VISIBLE
        }

        binding.btnApplyParsedCalendar.setOnClickListener {
            val cal = pendingParsedCalendar ?: return@setOnClickListener
            repo.saveYearCalendar(cal)
            currentYearMonth = YearMonth.of(cal.year, 1)
            selectedDate = LocalDate.of(cal.year, 1, 1)
            scheduleAlarmsAndWidgetsAsync()
            refreshAllTabs()
            binding.cardImportPreview.visibility = View.GONE
            pendingParsedCalendar = null
            binding.bottomNav.selectedItemId = R.id.nav_calendar
            Toast.makeText(this, "已应用 ${cal.year} 年日历", Toast.LENGTH_SHORT).show()
        }

        // SAF 本地备份与导出
        binding.btnExportBackup.setOnClickListener {
            val today = LocalDate.now().toString()
            exportBackupLauncher.launch("NSJ工作历_备份_${today}.json")
        }
        binding.btnImportBackup.setOnClickListener {
            importBackupLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
        }
        binding.btnExportCsv.setOnClickListener {
            val ym = currentYearMonth
            exportCsvLauncher.launch("NSJ考勤统计_${ym.year}-${String.format("%02d", ym.monthValue)}.csv")
        }
    }
}
