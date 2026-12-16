package com.pickup.app

import android.app.*
import android.content.*
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telecom.TelecomManager
import android.telephony.SmsManager
import android.telephony.SubscriptionManager

object Actions {
    /** "in 30 minutes", "in 2 hours", "half an hour", "an hour" (also Hindi units) -> minutes */
    fun parseMinutes(t: String): Int? {
        val l = t.lowercase()
        val m = Regex("(\\d+)\\s*(minute|min|hour|hr|मिनट|घंटे|घंटा|ghante|ghanta|నిమిష\\S*|గంట\\S*|ನಿಮಿಷ\\S*|ಗಂಟೆ\\S*|நிமிட\\S*|மணி\\S*)").find(l)
        if (m != null) {
            val n = m.groupValues[1].toIntOrNull()
            val u = m.groupValues[2]
            val hours = u.startsWith("h") || u.startsWith("घंट") || u.startsWith("ghant") || u.startsWith("గంట") || u.startsWith("ಗಂಟೆ") || u.startsWith("மணி")
            if (n != null && n > 0) return if (hours) n.coerceAtMost(24) * 60 else n.coerceAtMost(1440)
        }
        return when {
            "half an hour" in l || "half hour" in l -> 30
            Regex("\\b(an|one) hour\\b").containsMatchIn(l) -> 60
            else -> null
        }
    }

    fun human(m: Int): String =
        if (m >= 60 && m % 60 == 0) "${m / 60} hour${if (m >= 120) "s" else ""}"
        else "$m minute${if (m == 1) "" else "s"}"

    @Suppress("DEPRECATION")
    fun run(c: Context, action: String, number: String, text: String? = null, minutes: Int? = null) {
        val tm = c.getSystemService(TelecomManager::class.java)
        val who = Notifier.name(c, number)
        try {
            when (action) {
                "ANSWER" -> { tm.acceptRingingCall(); Store.log(c, "$who: answered"); if (Store.flag(c, "speaker", true)) speaker(c) }
                "DECLINE" -> { tm.endCall(); Store.log(c, "$who: declined") }
                "LATER" -> {
                    val m = minutes ?: 60
                    val msg = text ?: if (minutes != null) Strings.callback(c, m) else Store.text(c, "msg_later", Strings.later(c))
                    sms(c, number, msg); tm.endCall(); remind(c, number, m)
                    Store.log(c, "$who: texted, reminder in ${human(m)}")
                }
                "MEETING" -> { sms(c, number, text ?: Store.text(c, "msg_meeting", Strings.meeting(c))); tm.endCall(); Store.log(c, "$who: texted (meeting)") }
                "DRIVING" -> { sms(c, number, text ?: Store.text(c, "msg_driving", Strings.driving(c))); tm.endCall(); Store.log(c, "$who: texted (driving)") }
                "ASK" -> { sms(c, number, text ?: Strings.ask(c)); tm.endCall(); Store.log(c, "$who: asked who/why") }
                "CUSTOM" -> if (!text.isNullOrBlank()) { sms(c, number, text); tm.endCall(); Store.log(c, "$who: texted custom reply") }
            }
            val label = when (action) {
                "ANSWER" -> "Answered"; "DECLINE" -> "Declined"; "LATER" -> "Texted, will call later"
                "MEETING" -> "Texted (meeting)"; "DRIVING" -> "Texted (driving)"; "ASK" -> "Asked who/why"
                "CUSTOM" -> if (text.isNullOrBlank()) null else "Texted a reply"
                else -> null
            }
            if (label != null) Store.addHandled(c, number, label)
        } catch (e: Exception) { Store.log(c, "$who: $action failed (${e.javaClass.simpleName})") }
        c.getSystemService(NotificationManager::class.java).cancel(Notifier.NID)
    }

    /** Best effort: turn on the loudspeaker a moment after the call connects (skipped if a headset is connected). */
    fun speaker(c: Context) {
        val app = c.applicationContext
        val h = Handler(Looper.getMainLooper())
        for (d in longArrayOf(1200, 2500, 4500)) h.postDelayed({ forceSpeaker(app) }, d)
    }

    @Suppress("DEPRECATION")
    private fun forceSpeaker(c: Context) {
        try {
            val am = c.getSystemService(AudioManager::class.java)
            val headset = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET }
            if (headset) return
            if (Build.VERSION.SDK_INT >= 31) {
                am.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                    ?.let { am.setCommunicationDevice(it) }
            }
            am.isSpeakerphoneOn = true
        } catch (e: Exception) { }
    }

    /** Sends from the SIM that received the call (dual SIM) when known, otherwise the default SIM. Logs the result. */
    @Suppress("DEPRECATION")
    fun sms(c: Context, to: String, text: String, force: Boolean = false): Boolean {
        return try {
            if (to.none { it.isDigit() }) { Store.log(c, "Not texting: caller has no number"); return false }
            if (!force && Store.flag(c, "notextunknown", false) && Notifier.hasContactAccess(c) && Notifier.lookup(c, to) == null) { Store.log(c, "Not texting $to (not a saved contact)"); return false }
            val sp = Store.sp(c)
            val mode = sp.getInt("sms_sim", if (Store.flag(c, "simreply2", false)) 1 else 0)
            val sm = c.getSystemService(SubscriptionManager::class.java)
            val infos = try { sm.activeSubscriptionInfoList ?: emptyList() } catch (e: Exception) { emptyList() }
            fun slotSub(slot: Int): Int? = infos.firstOrNull { it.simSlotIndex == slot }?.subscriptionId
            val invalid = SubscriptionManager.INVALID_SUBSCRIPTION_ID
            // Device default: SMS default first, then voice default (when the phone is set to "ask every time")
            val dflt = listOf(SubscriptionManager.getDefaultSmsSubscriptionId(), SubscriptionManager.getDefaultVoiceSubscriptionId())
                .firstOrNull { it != invalid && infos.any { i -> i.subscriptionId == it } }
            val chosen = when (mode) { 1 -> Store.subFor(c, to); 2 -> slotSub(0); 3 -> slotSub(1); else -> null }
            val subToUse = chosen ?: dflt
            val slotTxt = infos.firstOrNull { it.subscriptionId == subToUse }?.let { "SIM ${it.simSlotIndex + 1}" } ?: "system default"
            Store.log(c, "SMS to $to via $slotTxt")
            val m = if (subToUse != null) SmsManager.getSmsManagerForSubscriptionId(subToUse)
                else if (Build.VERSION.SDK_INT >= 31) c.getSystemService(SmsManager::class.java)
                else SmsManager.getDefault()
            val parts = m.divideMessage(text)
            val sent = ArrayList<PendingIntent>()
            for (i in parts.indices) {
                sent.add(PendingIntent.getBroadcast(c, to.hashCode() + i,
                    Intent(c, ActionReceiver::class.java).setAction("SMS_SENT").putExtra("number", to),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            }
            m.sendMultipartTextMessage(to, null, parts, sent, null)
            true
        } catch (e: Exception) {
            Store.log(c, "SMS error to $to: ${e.javaClass.simpleName}")
            false
        }
    }

    fun remind(c: Context, number: String, minutes: Int = 60) {
        val am = c.getSystemService(AlarmManager::class.java)
        val p = PendingIntent.getBroadcast(c, number.hashCode(),
            Intent(c, ActionReceiver::class.java).setAction("REMIND").putExtra("number", number),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        am.set(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + minutes * 60_000L, p)
    }
}
