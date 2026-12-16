package com.pickup.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/** Wakes every ~15 minutes (and after a reboot / app update) to report status and fetch website commands. */
class HeartbeatReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val app = c.applicationContext
        Heartbeat.schedule(app)   // book the next one first, so a slow network never breaks the chain
        LiveService.sync(app)     // starts or stops the instant-commands link after a reboot, update or toggle
        if (Net.offline(app)) return
        if (Updater.due(app)) Thread { Updater.backgroundCheck(app) }.start()   // new GitHub release: once a day at most
        if (!Store.flag(app, "cloud_log", false)) return
        val pr = goAsync()
        Thread {
            try { CloudLog.heartbeat(app) } catch (e: Exception) { } finally { pr.finish() }
        }.start()
    }
}

object Heartbeat {
    private const val ACTION = "com.pickup.app.HEARTBEAT"

    fun schedule(c: Context) {
        try {
            val am = c.getSystemService(AlarmManager::class.java)
            val pi = PendingIntent.getBroadcast(c, 95, Intent(c, HeartbeatReceiver::class.java).setAction(ACTION),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            // Keep the updater heartbeat alive even when cloud call logging is disabled.
            if (!Net.offline(c)) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + 15 * 60_000L, pi)
            else am.cancel(pi)
        } catch (e: Exception) { }
    }
}

/** Optional always-on link: asks for website commands about once a minute while there is internet, so website buttons act within about a minute. */
class LiveService : Service() {
    @Volatile private var running = false
    private var worker: Thread? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        try {
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel(CH, "Remote link", NotificationManager.IMPORTANCE_MIN))
            val n = NotificationCompat.Builder(this, CH).setSmallIcon(android.R.drawable.ic_menu_share)
                .setContentTitle("Pickup is connected").setContentText("Ready for commands from your website")
                .setOngoing(true).setPriority(NotificationCompat.PRIORITY_MIN).build()
            if (Build.VERSION.SDK_INT >= 34) startForeground(8, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(8, n)
        } catch (e: Exception) {
            Store.log(this, "Remote link foreground start failed: ${e.javaClass.simpleName}")
            running = false
            worker?.interrupt()
            stopSelf(id)
            return START_NOT_STICKY
        }
        if (!running) {
            running = true
            worker = Thread { loop() }.also { it.isDaemon = true; it.start() }
        }
        return START_STICKY
    }

    private fun loop() {
        val app = applicationContext
        while (running) {
            if (!Store.flag(app, "cloud_log", false) || !Store.flag(app, "live_cmds", false) || Net.offline(app)) break
            if (!Net.connected(app)) {   // no signal: do not wake the radio, just look again in a minute
                try { Thread.sleep(60_000L) } catch (e: InterruptedException) { break }
                continue
            }
            val ok = try { CloudLog.fastPoll(app) } catch (e: Exception) { false }
            val recent = System.currentTimeMillis() - Store.sp(app).getLong("cmd_last_t", 0L) < 3 * 60_000L
            val saver = try { app.getSystemService(PowerManager::class.java).isPowerSaveMode } catch (e: Exception) { false }
            // 15 s for 3 minutes after a website command, then 60 s; 5 min in battery saver; 2 min after an error
            val wait = if (!ok) 120_000L else if (saver) 300_000L else if (recent) 15_000L else 60_000L
            try { Thread.sleep(wait) } catch (e: InterruptedException) { break }
        }
        running = false
        stopSelf()
    }

    override fun onDestroy() { running = false; worker?.interrupt(); super.onDestroy() }

    companion object {
        private const val CH = "pickup_live"

        /** Starts the link when both "Send call log to website" and "Instant commands" are on, stops it otherwise. */
        fun sync(c: Context) {
            try {
                val app = c.applicationContext
                val i = Intent(app, LiveService::class.java)
                if (Store.flag(app, "cloud_log", false) && Store.flag(app, "live_cmds", false)) ContextCompat.startForegroundService(app, i)
                else app.stopService(i)
            } catch (e: Exception) {
                android.util.Log.w("PickupLiveService", "Unable to sync foreground service", e)
            }
        }
    }
}
