package com.pickup.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.app.NotificationCompat

/** Adds an audible alarm-usage ringtone to a VIP call while the phone is in vibrate mode. */
class VipRingtoneService : Service() {
    companion object {
        const val ACTION_STOP = "com.pickup.app.VIP_RING_STOP"
        private const val CHANNEL = "callpilot_vip_alarm"
        private const val NOTIFICATION_ID = 7341
        private const val MAX_RING_DURATION_MS = 3 * 60_000L
    }

    private val handler = Handler(Looper.getMainLooper())
    private var ringtone: Ringtone? = null
    private var vibrator: Vibrator? = null
    private var phoneCallback: TelephonyCallback? = null
    private var legacyListener: PhoneStateListener? = null
    private var sawRinging = false
    private val timeout = Runnable { stopSelf() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (ringtone?.isPlaying == true) return START_NOT_STICKY
        try {
            createChannel()
            val stop = PendingIntent.getService(
                this, NOTIFICATION_ID,
                Intent(this, VipRingtoneService::class.java).setAction(ACTION_STOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle("VIP call")
                .setContentText("Priority ringtone is playing")
                .setOngoing(true)
                .setSilent(true)
                .addAction(android.R.drawable.ic_media_pause, "Stop", stop)
                .build()
            startForeground(NOTIFICATION_ID, notification)

            // Refuse playback unless call-state observation is available; otherwise an
            // answered call could leave the alarm running until the three-minute failsafe.
            val canObserveCall = checkSelfPermission(android.Manifest.permission.READ_PHONE_STATE) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED &&
                try { getSystemService(android.app.role.RoleManager::class.java)
                    ?.isRoleHeld(android.app.role.RoleManager.ROLE_DIALER) == true } catch (_: Exception) { false }
            if (!canObserveCall || !watchCallState()) {
                throw SecurityException("Default Phone role and Phone state permission are required")
            }
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: throw IllegalStateException("No ringtone is configured")
            ringtone = RingtoneManager.getRingtone(this, uri)
                ?: throw IllegalStateException("Could not load the ringtone")
            ringtone?.audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            ringtone?.isLooping = true
            ringtone?.play()
            if (ringtone?.isPlaying != true) throw IllegalStateException("Android refused alarm playback")

            startAlarmVibration()
            // Keep a hard cap even with call-state observation, as a final failsafe.
            handler.postDelayed(timeout, MAX_RING_DURATION_MS)
            return START_NOT_STICKY
        } catch (e: Exception) {
            android.util.Log.w("CallPilotVipRing", "VIP alarm ringtone failed", e)
            stopSelf(startId)
            return START_NOT_STICKY
        }
    }

    private fun startAlarmVibration() {
        try {
            val vib = getSystemService(Vibrator::class.java) ?: return
            if (!vib.hasVibrator()) return
            vibrator = vib
            val effect = VibrationEffect.createWaveform(longArrayOf(0L, 650L, 550L), 0)
            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            vib.vibrate(effect, attributes)
        } catch (e: Exception) {
            android.util.Log.w("CallPilotVipRing", "VIP vibration unavailable", e)
        }
    }

    private fun watchCallState(): Boolean {
        if (checkSelfPermission(android.Manifest.permission.READ_PHONE_STATE) != android.content.pm.PackageManager.PERMISSION_GRANTED) return false
        return try {
            val tm = getSystemService(TelephonyManager::class.java)
            if (Build.VERSION.SDK_INT >= 31) {
                val callback = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                    override fun onCallStateChanged(state: Int) {
                        if (state == TelephonyManager.CALL_STATE_RINGING) sawRinging = true
                        else if (sawRinging) handler.post { stopSelf() }

                    }
                }
                phoneCallback = callback
                tm.registerTelephonyCallback(mainExecutor, callback)
                true
            } else {
                @Suppress("DEPRECATION")
                val listener = object : PhoneStateListener() {
                    override fun onCallStateChanged(state: Int, phoneNumber: String?) {
                        if (state == TelephonyManager.CALL_STATE_RINGING) sawRinging = true
                        else if (sawRinging) handler.post { stopSelf() }

                    }
                }
                legacyListener = listener
                @Suppress("DEPRECATION")
                tm.listen(listener, PhoneStateListener.LISTEN_CALL_STATE)
                true
            }
        } catch (e: Exception) {
            android.util.Log.w("CallPilotVipRing", "Call-state listener unavailable", e)
            false
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "VIP ringtone status", NotificationManager.IMPORTANCE_MIN)
            )
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(timeout)
        try { ringtone?.stop() } catch (_: Exception) { }
        ringtone = null
        try { vibrator?.cancel() } catch (_: Exception) { }
        vibrator = null
        try {
            val tm = getSystemService(TelephonyManager::class.java)
            if (Build.VERSION.SDK_INT >= 31) phoneCallback?.let { tm.unregisterTelephonyCallback(it) }
            else {
                @Suppress("DEPRECATION")
                legacyListener?.let { tm.listen(it, PhoneStateListener.LISTEN_NONE) }
            }
        } catch (_: Exception) { }
        phoneCallback = null
        legacyListener = null
        try { getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID) } catch (_: Exception) { }
        super.onDestroy()
    }
}
