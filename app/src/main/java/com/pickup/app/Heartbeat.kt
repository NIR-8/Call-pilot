package com.pickup.app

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
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/** Boot/update hook only. Network work is delegated to WorkManager, not a receiver thread. */
class HeartbeatReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val app = c.applicationContext
        Heartbeat.schedule(app)
        LiveService.sync(app)
    }
}

/** Durable network-constrained heartbeat; WorkManager persists and reschedules it across reboots. */
object Heartbeat {
    private const val PERIODIC = "callpilot_heartbeat_periodic"
    private const val IMMEDIATE = "callpilot_heartbeat_immediate"

    fun schedule(c: Context) {
        try {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val periodic = PeriodicWorkRequestBuilder<HeartbeatWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()
            val work = WorkManager.getInstance(c.applicationContext)
            work.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, periodic)
            val once = OneTimeWorkRequestBuilder<HeartbeatWorker>()
                .setConstraints(constraints)
                .build()
            work.enqueueUniqueWork(IMMEDIATE, ExistingWorkPolicy.KEEP, once)
        } catch (e: Exception) {
            android.util.Log.w("CallPilotHeartbeat", "Unable to schedule background work", e)
        }
    }
}

class HeartbeatWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val app = applicationContext
        if (Net.offline(app)) return Result.success()
        return try {
            if (Updater.due(app)) Updater.backgroundCheck(app)
            if (Store.flag(app, "cloud_log", false)) CloudLog.heartbeat(app)
            Result.success()
        } catch (e: Exception) {
            Store.log(app, "Background sync deferred: ${e.javaClass.simpleName}")
            Result.retry()
        }
    }
}

/** Optional always-on link: asks for website commands about once a minute while there is internet, so website buttons act within about a minute. */
class LiveService : Service() {
    @Volatile private var running = false
    private var worker: Thread? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        if (i?.action == ACTION_PAUSE) {
            Store.sp(this).edit().putBoolean("live_cmds", false).apply()
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel(CH, "Remote link", NotificationManager.IMPORTANCE_MIN))
            val openApp = PendingIntent.getActivity(
                this, 81, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val pauseLink = PendingIntent.getService(
                this, 82, Intent(this, LiveService::class.java).setAction(ACTION_PAUSE),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val n = NotificationCompat.Builder(this, CH).setSmallIcon(android.R.drawable.ic_menu_share)
                .setContentTitle("CallPilot remote link is active")
                .setContentText("Tap to open CallPilot · Website commands enabled")
                .setContentIntent(openApp)
                .addAction(android.R.drawable.ic_media_pause, "Pause link", pauseLink)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setOnlyAlertOnce(true)
                .setOngoing(true).setPriority(NotificationCompat.PRIORITY_MIN).build()
            if (Build.VERSION.SDK_INT >= 34) startForeground(8, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(8, n)
        } catch (e: Exception) { stopSelf(); return START_NOT_STICKY }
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
                try { Thread.sleep(300_000L) } catch (e: InterruptedException) { break }
                continue
            }
            val ok = try { CloudLog.fastPoll(app) } catch (e: Exception) { false }
            val recent = System.currentTimeMillis() - Store.sp(app).getLong("cmd_last_t", 0L) < 3 * 60_000L
            val saver = try { app.getSystemService(PowerManager::class.java).isPowerSaveMode } catch (e: Exception) { false }
            // 15 s for 3 minutes after a command; 5 min idle; 10 min in battery saver; 2 min after errors.
            val wait = if (!ok) 120_000L else if (saver) 600_000L else if (recent) 15_000L else 300_000L
            try { Thread.sleep(wait) } catch (e: InterruptedException) { break }
        }
        running = false
        stopSelf()
    }

    override fun onDestroy() { running = false; worker?.interrupt(); super.onDestroy() }

    companion object {
        private const val CH = "pickup_live"
        private const val ACTION_PAUSE = "com.pickup.app.action.PAUSE_REMOTE_LINK"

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
