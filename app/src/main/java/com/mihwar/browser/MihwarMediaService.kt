package com.mihwar.browser

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

/**
 * Foreground Media & TTS Playback Service for Mihwar Browser (no external service).
 * Provides transport notification with Pause/Resume toggle and Stop controls.
 */
class MihwarMediaService : Service() {

    companion object {
        const val CHANNEL_ID = "mihwar_media_playback"
        const val NOTIF_ID = 9001
        const val ACTION_START = "com.mihwar.browser.action.MEDIA_START"
        const val ACTION_TOGGLE_PAUSE = "com.mihwar.browser.action.MEDIA_TOGGLE_PAUSE"
        const val ACTION_STOP = "com.mihwar.browser.action.MEDIA_STOP"
        const val BROADCAST_MEDIA_CONTROL = "com.mihwar.browser.broadcast.MEDIA_CONTROL"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_CONTROL_CMD = "extra_control_cmd"

        fun start(context: Context, title: String) {
            val intent = Intent(context, MihwarMediaService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_TITLE, title)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, MihwarMediaService::class.java))
        }
    }

    private var currentTitle: String = "التشغيل بالخلفية — مِحْوَر"
    private var paused: Boolean = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                sendControlBroadcast("stop")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_PAUSE -> {
                paused = !paused
                sendControlBroadcast(if (paused) "pause" else "resume")
                postNotification()
                return START_NOT_STICKY
            }
            else -> {
                paused = false
                currentTitle = intent?.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "التشغيل بالخلفية — مِحْوَر" }
                postNotification()
                return START_NOT_STICKY
            }
        }
    }

    private fun sendControlBroadcast(cmd: String) {
        sendBroadcast(Intent(BROADCAST_MEDIA_CONTROL).apply {
            setPackage(packageName)
            putExtra(EXTRA_CONTROL_CMD, cmd)
        })
    }

    private fun postNotification() {
        ensureChannel()
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val togglePending = PendingIntent.getService(
            this, 1, Intent(this, MihwarMediaService::class.java).apply { action = ACTION_TOGGLE_PAUSE },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopPending = PendingIntent.getService(
            this, 2, Intent(this, MihwarMediaService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stateText = if (paused) "متوقف مؤقتاً • $currentTitle" else currentTitle
        val toggleLabel = if (paused) "استئناف" else "إيقاف مؤقت"

        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_video)
            .setContentTitle("مساعد مِحْوَر • التشغيل بالخلفية")
            .setContentText(stateText)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPending)
            .addAction(R.drawable.ic_speaker, toggleLabel, togglePending)
            .addAction(R.drawable.ic_close, "إيقاف", stopPending)
            .build()

        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIF_ID, notif, fgsType)
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "مساعد مِحْوَر — الوسائط", NotificationManager.IMPORTANCE_LOW)
                )
            }
        }
    }
}
