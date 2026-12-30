package com.pickup.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.telephony.TelephonyManager

/** Rings VIP callers on the alarm stream when the phone is on vibrate, silent or Do Not Disturb. */
class VipRingReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        if (i.getStringExtra(TelephonyManager.EXTRA_STATE) != TelephonyManager.EXTRA_STATE_RINGING) {
            stop()
            return
        }
        val number = i.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER).orEmpty()
        if (number.isBlank() || ringing != null) return
        if (!Store.flag(c, "enabled", true) || !Store.flag(c, "vipring", true) || !Store.isVip(c, number)) return
        try {
            val audio = c.getSystemService(AudioManager::class.java)
            val quiet = audio.ringerMode != AudioManager.RINGER_MODE_NORMAL ||
                Settings.Global.getInt(c.contentResolver, "zen_mode", 0) != 0
            if (!quiet) return
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE) ?: return
            val tone = RingtoneManager.getRingtone(c.applicationContext, uri) ?: return
            tone.audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
            tone.isLooping = true
            tone.play()
            ringing = tone
            handler.postDelayed({ stop() }, 45_000L)
            Store.log(c, "  -> VIP on a quiet phone: ringing on the alarm volume")
        } catch (e: Exception) {
            Store.log(c, "  ! VIP ring failed: ${e.javaClass.simpleName}")
        }
    }

    companion object {
        private var ringing: Ringtone? = null
        private val handler = Handler(Looper.getMainLooper())

        private fun stop() {
            handler.removeCallbacksAndMessages(null)
            try { ringing?.stop() } catch (_: Exception) { }
            ringing = null
        }
    }
}
