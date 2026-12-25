package com.pickup.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat

/** Owner-triggered, time-limited audible locator. It never bypasses Android volume or Do Not Disturb. */
class FindDeviceService : Service() {
    companion object {
        const val ACTION_START = "com.pickup.app.FIND_DEVICE_RING"
        const val ACTION_STOP = "com.pickup.app.FIND_DEVICE_STOP_RING"
        private const val CHANNEL = "callpilot_find_device"
        private const val NOTIFICATION_ID = 912
        private const val MAX_RING_MS = 90_000L
    }

    private val handler = Handler(Looper.getMainLooper())
    private var ringtone: Ringtone? = null
    private val timeout = Runnable { stopSelf() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val commandSent = intent?.getLongExtra("command_sent", 0L) ?: 0L
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            createChannel()
            val stopIntent = Intent(this, FindDeviceService::class.java).setAction(ACTION_STOP)
            val stopPending = PendingIntent.getService(
                this, NOTIFICATION_ID, stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle("CallPilot · Find my device")
                .setContentText("Your phone is ringing because you requested it from Vault.")
                .setOngoing(true)
                .addAction(android.R.drawable.ic_media_pause, "Stop ringing", stopPending)
                .build()
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else startForeground(NOTIFICATION_ID, notification)

            stopRingtone()
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: throw IllegalStateException("No system ringtone is configured")
            ringtone = RingtoneManager.getRingtone(this, uri)
                ?: throw IllegalStateException("Could not load the system ringtone")
            ringtone?.audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            ringtone?.play()
            if (ringtone?.isPlaying != true) throw IllegalStateException("Android did not start ringtone playback")
            if (commandSent > 0L) CloudLog.recordCommandResult(this, commandSent,
                "Find my device: ringtone started for up to 90 seconds; use the phone notification to stop it")
            handler.removeCallbacks(timeout)
            handler.postDelayed(timeout, MAX_RING_MS)
            return START_NOT_STICKY
        } catch (e: Exception) {
            if (commandSent > 0L) CloudLog.recordCommandResult(this, commandSent,
                "Find my device ring failed: " + (e.message ?: "Android refused playback").take(80))
            stopSelf(startId)
            return START_NOT_STICKY
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(CHANNEL, "Find my device", NotificationManager.IMPORTANCE_HIGH)
            channel.description = "Shows when you ask CallPilot to ring this phone."
            manager.createNotificationChannel(channel)
        }
    }

    private fun stopRingtone() {
        try { ringtone?.stop() } catch (_: Exception) { }
        ringtone = null
    }

    override fun onDestroy() {
        handler.removeCallbacks(timeout)
        stopRingtone()
        try { getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID) } catch (_: Exception) { }
        super.onDestroy()
    }
}
