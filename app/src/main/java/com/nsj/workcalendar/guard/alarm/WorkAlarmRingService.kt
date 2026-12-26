package com.nsj.workcalendar.guard.alarm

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
import com.nsj.workcalendar.guard.todo.TodoAlarmScheduler
import com.nsj.workcalendar.guard.todo.TodoMemoStore
import com.nsj.workcalendar.guard.todo.TodoWidgetActionReceiver
import com.nsj.workcalendar.guard.widget.WidgetUpdater
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * 工作日闹钟与待办强提醒统一响铃前台服务。
 *
 * 完整保留 V2 锁屏亮屏（双 WakeLock + _v2 高优先级全屏通知渠道 + startActivity 兜底），
 * 并零破坏扩展待办强提醒 Extras（标题、备注/时间副标题、稍后提醒、关闭、关闭并标记完成）。
 */
class WorkAlarmRingService : Service() {

    companion object {
        const val ACTION_START_RING = "com.nsj.workcalendar.guard.workring.START"
        const val ACTION_DISMISS = "com.nsj.workcalendar.guard.workring.DISMISS"
        const val ACTION_SNOOZE = "com.nsj.workcalendar.guard.workring.SNOOZE"
        const val ACTION_DISMISS_AND_COMPLETE_TODO = "com.nsj.workcalendar.guard.workring.DISMISS_COMPLETE_TODO"
        const val ACTION_CLOSE_RING_UI = "com.nsj.workcalendar.guard.workring.CLOSE_UI"

        const val EXTRA_IS_TODO_ALARM = "extra_is_todo_alarm"
        const val EXTRA_TODO_ID = "extra_todo_id"
        const val EXTRA_TODO_OCCURRENCE_DATE = "extra_todo_occurrence_date"
        const val EXTRA_ALARM_SUBTITLE = "extra_alarm_subtitle"

        private const val CHANNEL_ID = "nsj_work_alarm_channel_v2"
        private const val FALLBACK_CHANNEL_ID = "nsj_work_alarm_fallback_channel_v2"
        private const val NOTIFICATION_ID = 4001
        private const val FALLBACK_NOTIFICATION_ID = 4002
        private const val MAX_RING_DURATION_MS = 10 * 60 * 1000L
        private const val SCREEN_WAKE_LOCK_MS = 10_000L
        private const val FADE_STEPS = 30
        private const val FADE_STEP_MS = 500L

        private const val UI_INTENT_FLAGS =
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_NO_USER_ACTION

        private val fullScreenReqSeq = AtomicInteger(40100)

        private val todoSyncExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "nsj-ring-todo-sync").apply { isDaemon = true }
        }

        fun postFallbackNotification(
            context: Context,
            alarmId: Int,
            label: String,
            isTodoAlarm: Boolean = false,
            todoId: String = "",
            todoOccurrenceDateIso: String = "",
            subtitle: String = ""
        ) {
            wakeScreenBriefly(context, "nsj:work_alarm_fallback_screen_wl")
            val nm = context.getSystemService(NotificationManager::class.java)
            val ch = NotificationChannel(
                FALLBACK_CHANNEL_ID,
                "工作日闹钟兜底提醒",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "工作日闹钟兜底全屏提醒"
                setBypassDnd(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            nm.createNotificationChannel(ch)

            val openIntent = Intent(context, WorkAlarmRingActivity::class.java).apply {
                addFlags(UI_INTENT_FLAGS)
                putExtra(WorkAlarmScheduler.EXTRA_ALARM_ID, alarmId)
                putExtra(WorkAlarmScheduler.EXTRA_ALARM_LABEL, label)
                putExtra(EXTRA_IS_TODO_ALARM, isTodoAlarm)
                putExtra(EXTRA_TODO_ID, todoId)
                putExtra(EXTRA_TODO_OCCURRENCE_DATE, todoOccurrenceDateIso)
                putExtra(EXTRA_ALARM_SUBTITLE, subtitle)
            }
            val reqCode = fullScreenReqSeq.incrementAndGet()
            val pi = PendingIntent.getActivity(
                context,
                reqCode,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val contentText = if (isTodoAlarm) {
                subtitle.ifBlank { "待办强提醒 · 点击关闭或稍后提醒" }
            } else {
                "点击关闭或稍后提醒"
            }
            val notif = NotificationCompat.Builder(context, FALLBACK_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_alarm)
                .setContentTitle(label)
                .setContentText(contentText)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setFullScreenIntent(pi, true)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            try {
                nm.notify(FALLBACK_NOTIFICATION_ID, notif)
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
    private val autoStopRunnable = Runnable { dismissAndFinish(rescheduleTodo = currentIsTodoAlarm) }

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

    private var currentAlarmId: Int = -1
    private var currentLabel: String = "工作日闹钟"
    private var currentVibrate: Boolean = true
    private var currentFadeIn: Boolean = true
    private var currentRingtoneUri: String = ""

    private var currentIsTodoAlarm: Boolean = false
    private var currentTodoId: String = ""
    private var currentTodoOccurrenceDate: String = ""
    private var currentSubtitle: String = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISMISS -> {
                val needRescheduleTodo = currentIsTodoAlarm ||
                    intent.getBooleanExtra(EXTRA_IS_TODO_ALARM, false)
                dismissAndFinish(rescheduleTodo = needRescheduleTodo)
                return START_NOT_STICKY
            }

            ACTION_DISMISS_AND_COMPLETE_TODO -> {
                val todoId = intent.getStringExtra(EXTRA_TODO_ID)?.trim()
                    .orEmpty()
                    .ifEmpty { currentTodoId }
                val occDateIso = intent.getStringExtra(EXTRA_TODO_OCCURRENCE_DATE)?.trim()
                    .orEmpty()
                    .ifEmpty { currentTodoOccurrenceDate }
                completeTodoAndDismiss(todoId, occDateIso)
                return START_NOT_STICKY
            }

            ACTION_SNOOZE -> {
                if (currentIsTodoAlarm && currentTodoId.isNotBlank()) {
                    TodoAlarmScheduler.scheduleSnooze(
                        context = this,
                        todoId = currentTodoId,
                        occurrenceDateIso = currentTodoOccurrenceDate,
                        title = currentLabel,
                        detail = currentSubtitle,
                        minutes = 5
                    )
                    dismissAndFinish(rescheduleTodo = false)
                } else {
                    WorkAlarmScheduler.scheduleSnooze(
                        context = this,
                        alarmId = currentAlarmId,
                        label = currentLabel,
                        vibrate = currentVibrate,
                        fadeIn = currentFadeIn,
                        ringtoneUri = currentRingtoneUri,
                        minutes = 5
                    )
                    dismissAndFinish(rescheduleTodo = false)
                }
                return START_NOT_STICKY
            }

            else -> {
                currentIsTodoAlarm = intent?.getBooleanExtra(EXTRA_IS_TODO_ALARM, false) ?: false
                currentTodoId = intent?.getStringExtra(EXTRA_TODO_ID)?.trim().orEmpty()
                currentTodoOccurrenceDate = intent?.getStringExtra(EXTRA_TODO_OCCURRENCE_DATE)?.trim().orEmpty()
                currentSubtitle = intent?.getStringExtra(EXTRA_ALARM_SUBTITLE)?.trim().orEmpty()

                currentAlarmId = intent?.getIntExtra(WorkAlarmScheduler.EXTRA_ALARM_ID, -1) ?: -1
                currentLabel = intent?.getStringExtra(WorkAlarmScheduler.EXTRA_ALARM_LABEL)
                    ?: if (currentIsTodoAlarm) "待办提醒" else "工作日闹钟"
                currentVibrate = intent?.getBooleanExtra(WorkAlarmScheduler.EXTRA_ALARM_VIBRATE, true) ?: true
                currentFadeIn = intent?.getBooleanExtra(WorkAlarmScheduler.EXTRA_ALARM_FADE_IN, true) ?: true
                currentRingtoneUri = intent?.getStringExtra(WorkAlarmScheduler.EXTRA_ALARM_RINGTONE_URI).orEmpty()

                acquireWakeLock()
                val uiIntent = buildUiIntent()
                val notif = buildNotification(uiIntent)
                val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                } else {
                    0
                }
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notif, fgType)
                try {
                    getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notif)
                } catch (_: Exception) {
                }

                startAudio(currentRingtoneUri, currentFadeIn)
                if (currentVibrate) startVibration() else stopVibration()

                try {
                    startActivity(uiIntent)
                } catch (_: Exception) {
                }

                mainHandler.removeCallbacks(autoStopRunnable)
                mainHandler.postDelayed(autoStopRunnable, MAX_RING_DURATION_MS)
                return START_NOT_STICKY
            }
        }
    }

    private fun buildUiIntent(): Intent =
        Intent(this, WorkAlarmRingActivity::class.java).apply {
            addFlags(UI_INTENT_FLAGS)
            putExtra(WorkAlarmScheduler.EXTRA_ALARM_ID, currentAlarmId)
            putExtra(WorkAlarmScheduler.EXTRA_ALARM_LABEL, currentLabel)
            putExtra(EXTRA_IS_TODO_ALARM, currentIsTodoAlarm)
            putExtra(EXTRA_TODO_ID, currentTodoId)
            putExtra(EXTRA_TODO_OCCURRENCE_DATE, currentTodoOccurrenceDate)
            putExtra(EXTRA_ALARM_SUBTITLE, currentSubtitle)
        }

    private fun buildNotification(uiIntent: Intent): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        val ch = NotificationChannel(
            CHANNEL_ID,
            "工作日闹钟响铃",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "工作日闹钟与待办强提醒全屏通知"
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
        val dismissPi = PendingIntent.getService(
            this,
            4011,
            Intent(this, WorkAlarmRingService::class.java).apply {
                action = ACTION_DISMISS
                putExtra(EXTRA_IS_TODO_ALARM, currentIsTodoAlarm)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val snoozePi = PendingIntent.getService(
            this,
            4012,
            Intent(this, WorkAlarmRingService::class.java).apply { action = ACTION_SNOOZE },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val contentText = if (currentIsTodoAlarm) {
            currentSubtitle.ifBlank { "NSJ 待办强提醒响铃中" }
        } else {
            "NSJ 工作日闹钟响铃中"
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_alarm)
            .setContentTitle(currentLabel)
            .setContentText(contentText)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setDefaults(0)
            .setOngoing(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setFullScreenIntent(fullScreenPi, true)
            .setContentIntent(fullScreenPi)
            .addAction(0, "小睡5分钟", snoozePi)
            .addAction(0, "关闭", dismissPi)

        if (currentIsTodoAlarm && currentTodoId.isNotBlank()) {
            val completePi = PendingIntent.getService(
                this,
                4013,
                Intent(this, WorkAlarmRingService::class.java).apply {
                    action = ACTION_DISMISS_AND_COMPLETE_TODO
                    putExtra(EXTRA_TODO_ID, currentTodoId)
                    putExtra(EXTRA_TODO_OCCURRENCE_DATE, currentTodoOccurrenceDate)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(0, "完成并关闭", completePi)
        }

        return builder.build()
    }

    private fun completeTodoAndDismiss(todoId: String, occurrenceDateIso: String) {
        val appContext = applicationContext
        dismissAndFinish(rescheduleTodo = false)

        if (todoId.isBlank()) {
            todoSyncExecutor.execute {
                TodoAlarmScheduler.rescheduleAll(appContext)
            }
            return
        }

        val targetDate = occurrenceDateIso.takeIf { it.isNotBlank() }?.let { raw ->
            try {
                LocalDate.parse(raw)
            } catch (_: DateTimeParseException) {
                null
            }
        } ?: LocalDate.now()

        todoSyncExecutor.execute {
            try {
                val store = TodoMemoStore.getInstance(appContext)
                val existing = store.getById(todoId)
                if (existing != null && !existing.isCompletedOn(targetDate)) {
                    store.toggleCompleted(id = todoId, onDate = targetDate)
                }
                TodoAlarmScheduler.rescheduleAll(appContext)
                WidgetUpdater.updateAll(appContext)
                val notifyIntent = Intent(TodoWidgetActionReceiver.ACTION_TODO_DATA_CHANGED).apply {
                    setPackage(appContext.packageName)
                    putExtra(TodoWidgetActionReceiver.EXTRA_TODO_ID, todoId)
                    putExtra(TodoWidgetActionReceiver.EXTRA_TARGET_DATE, targetDate.toString())
                }
                appContext.sendBroadcast(notifyIntent)
            } catch (_: Exception) {
            }
        }
    }

    private fun startAudio(customUriStr: String, fadeIn: Boolean) {
        stopAudio()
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
                    setDataSource(this@WorkAlarmRingService, uri)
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
        val pattern = longArrayOf(0, 700, 500)
        val effect = VibrationEffect.createWaveform(pattern, 0)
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
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "nsj:work_alarm_cpu_wl").apply {
                setReferenceCounted(false)
                acquire(MAX_RING_DURATION_MS)
            }
            @Suppress("DEPRECATION")
            screenWakeLock = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                    PowerManager.ACQUIRE_CAUSES_WAKEUP or
                    PowerManager.ON_AFTER_RELEASE,
                "nsj:work_alarm_screen_wl"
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
            nm?.cancel(NOTIFICATION_ID)
            nm?.cancel(FALLBACK_NOTIFICATION_ID)
        } catch (_: Exception) {
        }
    }

    private fun dismissAndFinish(rescheduleTodo: Boolean = false) {
        mainHandler.removeCallbacks(autoStopRunnable)
        stopAudio()
        stopVibration()
        releaseWakeLock()
        cancelAlarmNotifications()
        sendBroadcast(Intent(ACTION_CLOSE_RING_UI).setPackage(packageName))
        if (rescheduleTodo) {
            val appContext = applicationContext
            todoSyncExecutor.execute {
                try {
                    TodoAlarmScheduler.rescheduleAll(appContext)
                } catch (_: Exception) {
                }
            }
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(autoStopRunnable)
        stopAudio()
        stopVibration()
        releaseWakeLock()
        cancelAlarmNotifications()
        super.onDestroy()
    }
}
