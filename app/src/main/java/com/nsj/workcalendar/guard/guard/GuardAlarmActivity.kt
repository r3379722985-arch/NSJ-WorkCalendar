package com.nsj.workcalendar.guard.guard

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.nsj.workcalendar.guard.databinding.ActivityGuardAlarmBinding

class GuardAlarmActivity : AppCompatActivity() {

private lateinit var binding: ActivityGuardAlarmBinding
private var period: String = "morning"

private val closeReceiver = object : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == GuardAlarmService.ACTION_CLOSE_ALARM_UI) {
            finish()
        }
    }
}

override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setupLockScreenFlags()
    binding = ActivityGuardAlarmBinding.inflate(layoutInflater)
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

    bindPeriodFromIntent(intent)

    binding.btnOpenIhrNow.setOnClickListener {
        GuardAlarmService.stopAlarm(this)
        val pkg = ClockStateStore.getTargetPackage(this)
        if (pkg.isEmpty()) {
            Toast.makeText(this, "请先在主界面选择 i人事 软件", Toast.LENGTH_SHORT).show()
        } else {
            val launch = packageManager.getLaunchIntentForPackage(pkg)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (period == "morning" || period == "evening") {
                    ClockStateStore.startPendingAutoCheck(this, period)
                }
                startActivity(launch)
            } else {
                Toast.makeText(this, "无法启动所选软件，请重新选择", Toast.LENGTH_SHORT).show()
            }
        }
        finish()
    }

    binding.btnMarkDoneClose.setOnClickListener {
        GuardAlarmService.stopAlarm(this)
        GuardAlarmReceiver.cancelSnooze(this)
        when (period) {
            "morning" -> ClockStateStore.markMorningDoneToday(this, "")
            "evening" -> {
                GuardAlarmReceiver.cancelOvertimeDefer(this)
                ClockStateStore.markEveningDoneToday(this, "")
            }
        }
        finish()
    }

    binding.btnSnooze5.setOnClickListener {
        GuardAlarmService.stopAlarm(this)
        if (period != "test") {
            GuardAlarmReceiver.scheduleSnooze(this, period, 5)
            Toast.makeText(this, "5 分钟后将再次提醒", Toast.LENGTH_SHORT).show()
        }
        finish()
    }

    onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            Toast.makeText(this@GuardAlarmActivity, "请点击屏幕按钮操作闹钟", Toast.LENGTH_SHORT).show()
        }
    })

    ContextCompat.registerReceiver(
        this,
        closeReceiver,
        IntentFilter(GuardAlarmService.ACTION_CLOSE_ALARM_UI),
        ContextCompat.RECEIVER_NOT_EXPORTED
    )
}

override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    applyLockScreenWakeFlags()
    bindPeriodFromIntent(intent)
}

private fun bindPeriodFromIntent(sourceIntent: Intent?) {
    period = sourceIntent?.getStringExtra(GuardAlarmReceiver.EXTRA_PERIOD) ?: "morning"
    when (period) {
        "evening" -> {
            binding.tvGuardAlarmTitle.text = "别忘了下班打卡！"
            binding.tvGuardAlarmSubtitle.text = "还未检测到今天的 i人事 下班打卡记录，请顺手打卡"
        }

        "test" -> {
            binding.tvGuardAlarmTitle.text = "测试强力闹钟响铃中"
            binding.tvGuardAlarmSubtitle.text = "铃声与震动工作正常，点击下方按钮关闭"
        }

        else -> {
            binding.tvGuardAlarmTitle.text = "上班时间快到了！"
            binding.tvGuardAlarmSubtitle.text = "还未检测到今天的 i人事 上班打卡记录，请立刻打卡"
        }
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
