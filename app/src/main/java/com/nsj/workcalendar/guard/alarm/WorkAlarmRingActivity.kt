package com.nsj.workcalendar.guard.alarm

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.button.MaterialButton
import com.nsj.workcalendar.guard.data.CalendarRepository
import com.nsj.workcalendar.guard.databinding.ActivityWorkAlarmRingBinding
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * 工作日闹钟与待办强提醒共用全屏锁屏响铃界面。
 *
 * 完整保留 V2 锁屏亮屏策略（`setupLockScreenFlags()` 在 `setContentView` 前执行），
 * 在待办模式下动态展示待办徽章、备注/时间说明与「关闭并标记完成」操作按钮，零修改原有 XML。
 */
class WorkAlarmRingActivity : AppCompatActivity() {

    private lateinit var binding: ActivityWorkAlarmRingBinding
    private var btnCompleteTodo: MaterialButton? = null

    private var isTodoAlarm: Boolean = false
    private var todoId: String = ""
    private var todoOccurrenceDateIso: String = ""

    private val closeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            if (intent?.action == WorkAlarmRingService.ACTION_CLOSE_RING_UI) {
                finish()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setupLockScreenFlags()
        binding = ActivityWorkAlarmRingBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val baseL = binding.root.paddingLeft
        val baseT = binding.root.paddingTop
        val baseR = binding.root.paddingRight
        val baseB = binding.root.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(baseL + bars.left, baseT + bars.top, baseR + bars.right, baseB + bars.bottom)
            insets
        }

        ensureCompleteTodoButton()
        bindFromIntent(intent)

        binding.btnWorkAlarmDismiss.setOnClickListener {
            startService(Intent(this, WorkAlarmRingService::class.java).apply {
                action = WorkAlarmRingService.ACTION_DISMISS
                putExtra(WorkAlarmRingService.EXTRA_IS_TODO_ALARM, isTodoAlarm)
            })
            finish()
        }
        binding.btnWorkAlarmSnooze.setOnClickListener {
            startService(Intent(this, WorkAlarmRingService::class.java).apply {
                action = WorkAlarmRingService.ACTION_SNOOZE
            })
            finish()
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                Toast.makeText(this@WorkAlarmRingActivity, "请点击屏幕按钮关闭或小睡", Toast.LENGTH_SHORT).show()
            }
        })

        ContextCompat.registerReceiver(
            this,
            closeReceiver,
            IntentFilter(WorkAlarmRingService.ACTION_CLOSE_RING_UI),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyLockScreenWakeFlags()
        bindFromIntent(intent)
    }

    private fun ensureCompleteTodoButton() {
        if (btnCompleteTodo != null) return
        val density = resources.displayMetrics.density
        val button = MaterialButton(this).apply {
            text = "关闭并标记完成"
            textSize = 15.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            backgroundTintList = ColorStateList.valueOf(0xFF059669.toInt())
            cornerRadius = (16 * density).toInt()
            insetTop = 0
            insetBottom = 0
            visibility = View.GONE
            setOnClickListener {
                startService(Intent(this@WorkAlarmRingActivity, WorkAlarmRingService::class.java).apply {
                    action = WorkAlarmRingService.ACTION_DISMISS_AND_COMPLETE_TODO
                    putExtra(WorkAlarmRingService.EXTRA_TODO_ID, todoId)
                    putExtra(WorkAlarmRingService.EXTRA_TODO_OCCURRENCE_DATE, todoOccurrenceDateIso)
                })
                finish()
            }
        }
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            (54 * density).toInt()
        ).apply {
            topMargin = (12 * density).toInt()
        }
        val snoozeIdx = binding.root.indexOfChild(binding.btnWorkAlarmSnooze)
        if (snoozeIdx >= 0) {
            binding.root.addView(button, snoozeIdx, lp)
        } else {
            binding.root.addView(button, lp)
        }
        btnCompleteTodo = button
    }

    private fun bindFromIntent(sourceIntent: Intent?) {
        isTodoAlarm = sourceIntent?.getBooleanExtra(WorkAlarmRingService.EXTRA_IS_TODO_ALARM, false) ?: false
        todoId = sourceIntent?.getStringExtra(WorkAlarmRingService.EXTRA_TODO_ID)?.trim().orEmpty()
        todoOccurrenceDateIso = sourceIntent?.getStringExtra(WorkAlarmRingService.EXTRA_TODO_OCCURRENCE_DATE)?.trim().orEmpty()
        val subtitle = sourceIntent?.getStringExtra(WorkAlarmRingService.EXTRA_ALARM_SUBTITLE)?.trim().orEmpty()

        val badgeView = binding.root.getChildAt(0) as? TextView
        val nowTime = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
        val today = LocalDate.now()

        binding.tvWorkAlarmTime.text = nowTime
        binding.tvWorkAlarmDate.gravity = Gravity.CENTER

        if (isTodoAlarm) {
            badgeView?.text = "NSJ 待办强提醒"
            val label = sourceIntent?.getStringExtra(WorkAlarmScheduler.EXTRA_ALARM_LABEL)
                ?.trim()
                .orEmpty()
                .ifEmpty { "待办提醒" }
            binding.tvWorkAlarmLabel.text = label
            binding.tvWorkAlarmDate.maxLines = 4
            binding.tvWorkAlarmDate.text = if (subtitle.isNotEmpty()) {
                subtitle
            } else {
                "${today.monthValue}月${today.dayOfMonth}日 · 待办定时提醒"
            }
            btnCompleteTodo?.visibility = if (todoId.isNotEmpty()) View.VISIBLE else View.GONE
        } else {
            badgeView?.text = "NSJ 工作日闹钟"
            val label = sourceIntent?.getStringExtra(WorkAlarmScheduler.EXTRA_ALARM_LABEL) ?: "工作日闹钟"
            val info = CalendarRepository(this).getDayInfo(today)
            binding.tvWorkAlarmLabel.text = label
            binding.tvWorkAlarmDate.maxLines = 2
            binding.tvWorkAlarmDate.text =
                "${today.monthValue}月${today.dayOfMonth}日 · ${info.displayLabel}" +
                    if (info.note.isNotBlank()) " (${info.note})" else ""
            btnCompleteTodo?.visibility = View.GONE
        }
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(closeReceiver)
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    private fun setupLockScreenFlags() {
        applyLockScreenWakeFlags()
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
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
    }

    private fun applyLockScreenWakeFlags() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        @Suppress("DEPRECATION")
        window.addFlags(
            WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        )
        val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            km != null &&
            km.isKeyguardLocked &&
            !km.isDeviceSecure
        ) {
            try {
                km.requestDismissKeyguard(this, null)
            } catch (_: Exception) {
            }
        }
    }
}
