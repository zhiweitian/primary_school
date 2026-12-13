package com.zhiwei.primaryschool

import android.app.ActivityManager
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat

class KeepAliveService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var screenOn = true
    private var lastSec = -1L
    private var lastBeatLog = 0L
    private var wake: PowerManager.WakeLock? = null

    private val screenRecv = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    Prefs.pausePlayClock()
                    screenOn = false
                    if (Prefs.isParentUnlocked()) {
                        Watch.log(this@KeepAliveService, "parent unlock ended (screen off)")
                        Kiosk.parentRelock(this@KeepAliveService)
                    }
                    if (Prefs.isPlayActive()) armExpire() else cancelExpire()
                    syncWake()
                    show()
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    screenOn = true
                    Prefs.resumePlayClock()
                    if (Prefs.isPlayActive()) armExpire()
                    syncWake()
                    show()
                    handler.removeCallbacks(loop)
                    handler.post(loop)
                }
            }
        }
    }

    private val loop = object : Runnable {
        override fun run() {
            tick()
            val delay = when {
                Prefs.isPlayActive() -> 400L
                Prefs.isParentUnlocked() -> 2_000L
                shouldEnforceStudy() && !isLockTaskLocked() -> 1_000L
                else -> 15_000L
            }
            handler.postDelayed(this, delay)
        }
    }

    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        val idle = System.currentTimeMillis() - Prefs.lastBeat()
        val play = Prefs.isPlayActive()
        if (Prefs.lastBeat() > 0L && idle > 20_000L) {
            Watch.log(this, if (play) "killed during play idle=${idle / 1000}s" else "killed idle=${idle / 1000}s")
        }
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        screenOn = pm.isInteractive
        Watch.log(this, "KeepAlive create idle=${idle / 1000}s owner=${Kiosk.isOwner(this)} play=$play bat=${Perms.batteryOn(this)}")
        registerReceiver(
            screenRecv,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
        )
        ensureChannels()
        startForeground(NOTE_ID, note())
        syncWake()
        handler.post(loop)
        armWatch(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTE_ID, note())
        when (intent?.action) {
            ACTION_EXPIRE -> expire()
            ACTION_WATCH -> tick()
            else -> {
                handler.removeCallbacks(loop)
                handler.post(loop)
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        Watch.log(this, "KeepAlive destroy play=${Prefs.isPlayActive()}")
        handler.removeCallbacks(loop)
        cancelExpire()
        releaseWake()
        if (Prefs.isPlayActive()) armWatch(applicationContext, 5_000L)
        try {
            unregisterReceiver(screenRecv)
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun tick() {
        if (Prefs.parentUnlockExpired()) {
            Watch.log(this, "parent unlock timed out")
            Kiosk.parentRelock(this)
        }
        if (Prefs.isPlayFlag() && Prefs.playRemainingMs() <= 0L) {
            expire()
            return
        }
        syncWake()
        if (Prefs.isPlayActive()) {
            val sec = Prefs.playRemainingMs() / 1000
            if (sec != lastSec) {
                lastSec = sec
                show()
            }
            armExpire()
            armWatch(this, 12_000L)
        } else if (shouldEnforceStudy() && !isLockTaskLocked()) {
            Kiosk.bringStudy(this)
        }
        val now = SystemClock.elapsedRealtime()
        if (now - lastBeatLog > 14_000L) {
            lastBeatLog = now
            if (!Prefs.isPlayActive()) show()
            Watch.log(
                this,
                "beat owner=${Kiosk.isOwner(this)} locked=${isLockTaskLocked()} play=${Prefs.isPlayActive()} bat=${Perms.batteryOn(this)}"
            )
            if (!Prefs.isPlayActive()) armWatch(this)
        }
    }

    private fun shouldEnforceStudy(): Boolean {
        return !Prefs.isPlayFlag() &&
            Kiosk.isOwner(this) &&
            screenOn &&
            !Prefs.isParentUnlocked()
    }

    private fun isLockTaskLocked(): Boolean {
        val am = getSystemService(ActivityManager::class.java) ?: return false
        return am.lockTaskModeState == ActivityManager.LOCK_TASK_MODE_LOCKED
    }

    private fun syncWake() {
        if (Prefs.isPlayActive() && screenOn) holdWake() else releaseWake()
    }

    private fun holdWake() {
        if (wake?.isHeld == true) return
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "primaryschool:play").apply {
            setReferenceCounted(false)
            acquire(10 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWake() {
        wake?.let { if (it.isHeld) it.release() }
        wake = null
    }

    private fun show() {
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTE_ID, note())
    }

    private fun expire() {
        if (!Prefs.isPlayFlag()) {
            startForeground(NOTE_ID, note())
            return
        }
        Prefs.endPlay()
        releaseWake()
        Watch.log(this, "play end")
        cancelExpire()
        val launch = Intent(this, LauncherActivity::class.java)
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            )
            .putExtra("expired", true)
        val full = PendingIntent.getActivity(
            this, 2, launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(
            2,
            NotificationCompat.Builder(this, CH_END)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("时间到了，继续做题")
                .setContentIntent(full)
                .setFullScreenIntent(full, true)
                .setAutoCancel(true)
                .setTimeoutAfter(5_000L)
                .build()
        )
        Kiosk.bringStudy(this)
        startForeground(NOTE_ID, note())
        armWatch(this)
        handler.removeCallbacks(loop)
        handler.postDelayed(loop, 1_000L)
    }

    private fun armExpire() {
        val left = Prefs.playRemainingMs()
        if (left <= 0L || !screenOn) {
            cancelExpire()
            return
        }
        val am = getSystemService(ALARM_SERVICE) as AlarmManager
        val at = SystemClock.elapsedRealtime() + left
        try {
            if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, expirePi())
            } else {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, expirePi())
            }
        } catch (_: Exception) {
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, expirePi())
        }
    }

    private fun cancelExpire() {
        (getSystemService(ALARM_SERVICE) as AlarmManager).cancel(expirePi())
    }

    private fun expirePi(): PendingIntent {
        val i = Intent(this, KeepAliveService::class.java).setAction(ACTION_EXPIRE)
        return PendingIntent.getForegroundService(
            this, 3, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun ensureChannels() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CH, "小学练习", NotificationManager.IMPORTANCE_DEFAULT)
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_PLAY, "自由时间", NotificationManager.IMPORTANCE_HIGH)
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_END, "时间到", NotificationManager.IMPORTANCE_HIGH)
        )
    }

    private fun note(): Notification {
        val play = Prefs.isPlayActive()
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, LauncherActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val ch = if (play) CH_PLAY else CH
        val b = NotificationCompat.Builder(this, ch)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(if (play) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_SERVICE)
        return when {
            Prefs.isParentUnlocked() -> {
                val ms = Prefs.parentUnlockRemainingMs()
                b.setContentTitle("家长已解锁")
                    .setContentText("到时间或关屏后自动重新锁定")
                    .setUsesChronometer(true)
                    .setChronometerCountDown(true)
                    .setWhen(System.currentTimeMillis() + ms)
                    .build()
            }
            play && screenOn -> {
                val ms = Prefs.playRemainingMs()
                b.setContentTitle("还可以玩 ${fmt(ms)}")
                    .setContentText("到点会自动回到练习")
                    .setUsesChronometer(true)
                    .setChronometerCountDown(true)
                    .setWhen(System.currentTimeMillis() + ms)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .build()
            }
            play -> b.setContentTitle("计时已暂停").setContentText("亮屏后继续扣时间").build()
            else -> b.setContentTitle("小学练习运行中").setContentText("做题攒积分换自由时间").build()
        }
    }

    companion object {
        private const val CH = "desk2"
        private const val CH_PLAY = "play_live"
        private const val CH_END = "play_end"
        private const val NOTE_ID = 8
        const val ACTION_WATCH = "com.zhiwei.primaryschool.WATCH"
        const val ACTION_EXPIRE = "com.zhiwei.primaryschool.EXPIRE"

        fun start(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, KeepAliveService::class.java))
        }

        fun armWatch(ctx: Context, delayMs: Long = if (Prefs.isPlayActive()) 12_000L else 45_000L) {
            Prefs.init(ctx)
            val am = ctx.getSystemService(ALARM_SERVICE) as AlarmManager
            val at = SystemClock.elapsedRealtime() + delayMs
            val pi = PendingIntent.getBroadcast(
                ctx, 9,
                Intent(ctx, WatchAlarmReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            try {
                if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
                    am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi)
                } else {
                    am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi)
                }
            } catch (_: Exception) {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi)
            }
        }

        fun fmt(ms: Long): String {
            val sec = (ms / 1000).coerceAtLeast(0)
            return "${sec / 60}:${(sec % 60).toString().padStart(2, '0')}"
        }
    }
}
