package com.nsj.workcalendar.guard.guard

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.nsj.workcalendar.guard.R
import java.util.concurrent.atomic.AtomicInteger

class GuardAlarmService : Service() {

companion object {
    const val ACTION_START = "com.nsj.workcalendar.guard.guardring.START"
    const val ACTION_STOP = "com.nsj.workcalendar.guard.guardring.STOP"
    const val ACTION_CLOSE_ALARM_UI = "com.nsj.workcalendar.guard.guardring.CLOSE_UI"

    private const val CHANNEL_ID = "clock_guard_alarm_ch_v2"
    private const val FALLBACK_CHANNEL_ID = "clock_guard_alarm_fallback_ch_v2"
    private const val NOTIF_ID = 2001
    private const val FALLBACK_NOTIF_ID = 2002
    private const val MAX_RING_DURATION_MS = 10 * 60 * 1000L
    private const val SCREEN_WAKE_LOCK_MS = 10_000L
    private const val FADE_STEPS = 30
    private const val FADE_STEP_MS = 500L

    private const val UI_INTENT_FLAGS =
        Intent.FLAG_ACTIVITY_NEW_TASK or
            Intent.FLAG_ACTIVITY_CLEAR_TOP or
            Intent.FLAG_ACTIVITY_SINGLE_TOP or
            Intent.FLAG_ACTIVITY_NO_USER_ACTION

    private val fullScreenReqSeq = AtomicInteger(20100)

    fun startAlarm(context: Context, period: String) {
        val intent = Intent(context, GuardAlarmService::class.java).apply {
            action = ACTION_START
            putExtra(GuardAlarmReceiver.EXTRA_PERIOD, period)
        }
        try {
            context.startForegroundService(intent)
        } catch (_: Exception) {
            postFallbackNotification(context, period)
        }
    }

    fun stopAlarm(context: Context) {
        context.stopService(Intent(context, GuardAlarmService::class.java))
        try {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm?.cancel(NOTIF_ID)
            nm?.cancel(FALLBACK_NOTIF_ID)
        } catch (_: Exception) {
        }
        context.sendBroadcast(Intent(ACTION_CLOSE_ALARM_UI).setPackage(context.packageName))
    }

    fun postFallbackNotification(context: Context, period: String) {
        wakeScreenBriefly(context, "nsj:guard_alarm_fallback_screen_wl")
        val nm = context.getSystemService(NotificationManager::class.java)
        val ch = NotificationChannel(
            FALLBACK_CHANNEL_ID,
            "未打卡兜底提醒",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "未打卡强力兜底全屏提醒"
            setBypassDnd(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        nm.createNotificationChannel(ch)

        val openIntent = Intent(context, GuardAlarmActivity::class.java).apply {
            addFlags(UI_INTENT_FLAGS)
            putExtra(GuardAlarmReceiver.EXTRA_PERIOD, period)
        }
        val reqCode = fullScreenReqSeq.incrementAndGet()
        val pi = PendingIntent.getActivity(
            context,
            reqCode,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = when (period) {
            "evening" -> "下班还没打卡！"
            "test" -> "测试强力闹钟响铃中"
            else -> "上班时间快到了，还没打卡！"
        }
        val notif = NotificationCompat.Builder(context, FALLBACK_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_alarm)
            .setContentTitle(title)
            .setContentText("点击立即打开 i人事 打卡")
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setFullScreenIntent(pi, true)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        try {
            nm.notify(FALLBACK_NOTIF_ID, notif)
        } catch (_: Exception) {
        }
        try {
            context.startActivity(openIntent)
        } catch (_: Exception) {
        }
    }

    private fun wakeScreenBriefly(context: Context, tag: String) {
        try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            @Suppress("DEPRECATION")
            val wl = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                    PowerManager.ACQUIRE_CAUSES_WAKEUP or
                    PowerManager.ON_AFTER_RELEASE,
                tag
            )
            wl.setReferenceCounted(false)
            wl.acquire(SCREEN_WAKE_LOCK_MS)
        } catch (_: Exception) {
        }
    }
}

private var mediaPlayer: MediaPlayer? = null
private var vibrator: Vibrator? = null
private var wakeLock: PowerManager.WakeLock? = null
private var screenWakeLock: PowerManager.WakeLock? = null
private val mainHandler = Handler(Looper.getMainLooper())
private val autoStopRunnable = Runnable { stopForegroundAndFinish() }

private var fadeStep = 0
private val fadeRunnable = object : Runnable {
    override fun run() {
        val mp = mediaPlayer ?: return
        fadeStep++
        val vol = (0.25f + 0.75f * (fadeStep.toFloat() / FADE_STEPS)).coerceAtMost(1.0f)
        try {
            mp.setVolume(vol, vol)
        } catch (_: Exception) {
            return
        }
        if (fadeStep < FADE_STEPS) {
            mainHandler.postDelayed(this, FADE_STEP_MS)
        }
    }
}

override fun onBind(intent: Intent?): IBinder? = null

override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent?.action == ACTION_STOP) {
        stopForegroundAndFinish()
        return START_NOT_STICKY
    }

    val period = intent?.getStringExtra(GuardAlarmReceiver.EXTRA_PERIOD) ?: "morning"
    acquireWakeLock()
    val uiIntent = buildUiIntent(period)
    val notif = buildNotification(uiIntent, period)
    val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
    } else {
        0
    }
    ServiceCompat.startForeground(this, NOTIF_ID, notif, fgType)
    try {
        getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, notif)
    } catch (_: Exception) {
    }

    startAudio()
    startVibration()

    try {
        startActivity(uiIntent)
    } catch (_: Exception) {
    }

    mainHandler.removeCallbacks(autoStopRunnable)
    mainHandler.postDelayed(autoStopRunnable, MAX_RING_DURATION_MS)
    return START_NOT_STICKY
}

private fun buildUiIntent(period: String): Intent =
    Intent(this, GuardAlarmActivity::class.java).apply {
        addFlags(UI_INTENT_FLAGS)
        putExtra(GuardAlarmReceiver.EXTRA_PERIOD, period)
    }

private fun buildNotification(uiIntent: Intent, period: String): Notification {
    val nm = getSystemService(NotificationManager::class.java)
    val ch = NotificationChannel(
        CHANNEL_ID,
        "未打卡强力闹钟",
        NotificationManager.IMPORTANCE_HIGH
    ).apply {
        description = "上班或下班未打卡时弹出全屏闹钟"
        setSound(null, null)
        enableVibration(false)
        enableLights(true)
        setBypassDnd(true)
        lockscreenVisibility = Notification.VISIBILITY_PUBLIC
    }
    nm.createNotificationChannel(ch)

    val fullScreenReqCode = fullScreenReqSeq.incrementAndGet()
    val fullScreenPi = PendingIntent.getActivity(
        this,
        fullScreenReqCode,
        uiIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    val stopPi = PendingIntent.getService(
        this,
        2011,
        Intent(this, GuardAlarmService::class.java).apply { action = ACTION_STOP },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    val title = when (period) {
        "evening" -> "别忘了下班打卡！"
        "test" -> "测试强力闹钟"
        else -> "上班时间快到了！"
    }

    return NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_stat_alarm)
        .setContentTitle(title)
        .setContentText("点击立即打开 i人事 打卡")
        .setPriority(NotificationCompat.PRIORITY_MAX)
        .setCategory(NotificationCompat.CATEGORY_ALARM)
        .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        .setDefaults(0)
        .setOngoing(true)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .setFullScreenIntent(fullScreenPi, true)
        .setContentIntent(fullScreenPi)
        .addAction(0, "关闭闹钟", stopPi)
        .build()
}

private fun startAudio() {
    stopAudio()
    val fadeIn = ClockStateStore.isGuardFadeInEnabled(this)
    val customUriStr = ClockStateStore.getGuardRingtoneUri(this)
    val candidates = ArrayList<Uri>()
    if (customUriStr.isNotBlank()) {
        try {
            candidates.add(Uri.parse(customUriStr))
        } catch (_: Exception) {
        }
    }
    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)?.let { candidates.add(it) }
    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)?.let { candidates.add(it) }
    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)?.let { candidates.add(it) }

    for (uri in candidates) {
        var player: MediaPlayer? = null
        try {
            player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                setDataSource(this@GuardAlarmService, uri)
                isLooping = true
                prepare()
                if (fadeIn) {
                    setVolume(0.25f, 0.25f)
                } else {
                    setVolume(1.0f, 1.0f)
                }
                start()
            }
            mediaPlayer = player
            if (fadeIn) {
                fadeStep = 0
                mainHandler.removeCallbacks(fadeRunnable)
                mainHandler.postDelayed(fadeRunnable, FADE_STEP_MS)
            }
            return
        } catch (_: Exception) {
            try {
                player?.release()
            } catch (_: Exception) {
            }
        }
    }
}

private fun stopAudio() {
    mainHandler.removeCallbacks(fadeRunnable)
    try {
        mediaPlayer?.stop()
    } catch (_: Exception) {
    }
    try {
        mediaPlayer?.release()
    } catch (_: Exception) {
    }
    mediaPlayer = null
}

private fun startVibration() {
    stopVibration()
    vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
    }
    val effect = VibrationEffect.createWaveform(longArrayOf(0, 800, 400), 0)
    try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val attrs = VibrationAttributes.Builder()
                .setUsage(VibrationAttributes.USAGE_ALARM)
                .build()
            vibrator?.vibrate(effect, attrs)
        } else {
            @Suppress("DEPRECATION")
            val audioAttrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            @Suppress("DEPRECATION")
            vibrator?.vibrate(effect, audioAttrs)
        }
    } catch (_: Exception) {
    }
}

private fun stopVibration() {
    try {
        vibrator?.cancel()
    } catch (_: Exception) {
    }
    vibrator = null
}

private fun acquireWakeLock() {
    releaseWakeLock()
    try {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "nsj:guard_alarm_cpu_wl").apply {
            setReferenceCounted(false)
            acquire(MAX_RING_DURATION_MS)
        }
        @Suppress("DEPRECATION")
        screenWakeLock = pm.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                PowerManager.ACQUIRE_CAUSES_WAKEUP or
                PowerManager.ON_AFTER_RELEASE,
            "nsj:guard_alarm_screen_wl"
        ).apply {
            setReferenceCounted(false)
            acquire(SCREEN_WAKE_LOCK_MS)
        }
    } catch (_: Exception) {
    }
}

private fun releaseWakeLock() {
    try {
        if (screenWakeLock?.isHeld == true) screenWakeLock?.release()
    } catch (_: Exception) {
    }
    screenWakeLock = null

    try {
        if (wakeLock?.isHeld == true) wakeLock?.release()
    } catch (_: Exception) {
    }
    wakeLock = null
}

private fun cancelAlarmNotifications() {
    try {
        val nm = getSystemService(NotificationManager::class.java)
        nm?.cancel(NOTIF_ID)
        nm?.cancel(FALLBACK_NOTIF_ID)
    } catch (_: Exception) {
    }
}

private fun stopForegroundAndFinish() {
    mainHandler.removeCallbacks(autoStopRunnable)
    stopAudio()
    stopVibration()
    releaseWakeLock()
    cancelAlarmNotifications()
    sendBroadcast(Intent(ACTION_CLOSE_ALARM_UI).setPackage(packageName))
    stopForeground(STOP_FOREGROUND_REMOVE)
    stopSelf()
}

override fun onDestroy() {
    mainHandler.removeCallbacks(autoStopRunnable)
    stopAudio()
    stopVibration()
    releaseWakeLock()
    cancelAlarmNotifications()
    sendBroadcast(Intent(ACTION_CLOSE_ALARM_UI).setPackage(packageName))
    super.onDestroy()
}


}
