package com.pickup.app

import java.util.Locale

import android.app.*
import android.content.*
import android.os.Build
import android.telecom.TelecomManager
import android.telephony.SmsManager
import android.telephony.SubscriptionManager

object Actions {
    /** "in 30 minutes", "in 2 hours", "half an hour", "an hour" (also Hindi units) -> minutes */
    fun parseMinutes(t: String): Int? {
        val l = t.lowercase(Locale.ROOT)
        if ("half an hour" in l || "half hour" in l) return 30
        if (Regex("\\b(an|one) hour\\b").containsMatchIn(l)) return 60
        val hour = Regex("(\\d+(?:\\.\\d+)?)\\s*(hours?|hrs?|घंटे|घंटा|ghante|ghanta|గంట\\S*|ಗಂಟೆ\\S*|மணி\\S*)").find(l)
        val minute = Regex("(\\d+)\\s*(minutes?|mins?|నిమిష\\S*|ನಿಮಿಷ\\S*|நிமிட\\S*|मिनट)").find(l)
        val h = hour?.groupValues?.get(1)?.toDoubleOrNull()
        val m = minute?.groupValues?.get(1)?.toIntOrNull()
        val total = ((h ?: 0.0) * 60.0 + (m ?: 0)).toInt()
        return total.takeIf { it in 1..1440 }
    }
    fun human(m: Int): String =
        if (m >= 60 && m % 60 == 0) "${m / 60} hour${if (m >= 120) "s" else ""}"
        else "$m minute${if (m == 1) "" else "s"}"

    @Suppress("DEPRECATION")
    private fun endCall(c: Context, tm: TelecomManager, number: String): Boolean {
        val call = CallSession.findCall(number)
        if (call != null) {
            if (call.state == android.telecom.Call.STATE_RINGING) call.reject(false, null) else call.disconnect()
            return true
        }
        return tm.endCall()
    }

    @Suppress("DEPRECATION")
    fun run(c: Context, action: String, number: String, text: String? = null, minutes: Int? = null) {
        val tm = c.getSystemService(TelecomManager::class.java)
        val who = Notifier.name(c, number)
        var smsFailed = false
        try {
            when (action) {
                "ANSWER" -> {
                    val call = CallSession.findCall(number)
                    if (call != null) {
                        if (call.state != android.telecom.Call.STATE_RINGING) {
                            c.getSystemService(NotificationManager::class.java).cancel(Notifier.NID)
                            return // A delayed Answer PendingIntent must never affect a later call.
                        }
                        call.answer(android.telecom.VideoProfile.STATE_AUDIO_ONLY)
                    } else {
                        val pendingNumber = Store.sp(c).getString("miss_pending_number", "").orEmpty()
                        val state = c.getSystemService(android.telephony.TelephonyManager::class.java).callState
                        if (pendingNumber != number || state != android.telephony.TelephonyManager.CALL_STATE_RINGING) {
                            c.getSystemService(NotificationManager::class.java).cancel(Notifier.NID)
                            return
                        }
                        tm.acceptRingingCall()
                    }
                    Store.log(c, "$who: answered")
                }
                "DECLINE" -> {
                    val call = CallSession.findCall(number)
                    if (call != null) {
                        if (call.state == android.telecom.Call.STATE_RINGING) call.reject(false, null)
                        else call.disconnect()
                        Store.log(c, "$who: declined/ended")
                    } else if (endCall(c, tm, number)) Store.log(c, "$who: declined")
                    else throw SecurityException("Android did not allow CallPilot to end this call")
                }
                "LATER" -> {
                    val m = minutes ?: 60
                    val msg = text ?: if (minutes != null) Strings.callback(c, m) else Store.text(c, "msg_later", Strings.later(c))
                    smsFailed = !sms(c, number, msg)
                    if (!smsFailed) {
                        endCall(c, tm, number)
                        remind(c, number, m)
                        Store.log(c, "$who: reply submitted, reminder in ${human(m)}")
                    }
                }
                "MEETING" -> {
                    smsFailed = !sms(c, number, text ?: Store.text(c, "msg_meeting", Strings.meeting(c)))
                    if (!smsFailed) { endCall(c, tm, number); Store.log(c, "$who: texted (meeting)") }
                }
                "DRIVING" -> {
                    smsFailed = !sms(c, number, text ?: Store.text(c, "msg_driving", Strings.driving(c)))
                    if (!smsFailed) { endCall(c, tm, number); Store.log(c, "$who: texted (driving)") }
                }
                "ASK" -> {
                    smsFailed = !sms(c, number, text ?: Strings.ask(c))
                    if (!smsFailed) { endCall(c, tm, number); Store.log(c, "$who: asked who/why") }
                }
                "CUSTOM" -> if (!text.isNullOrBlank()) {
                    smsFailed = !sms(c, number, text)
                    if (!smsFailed) { endCall(c, tm, number); Store.log(c, "$who: texted custom reply") }
                }
            }
            if (smsFailed) {
                Store.log(c, "$who: $action SMS was not submitted; the incoming call was left ringing")
                Notifier.smsFailed(c, number, action)
                return
            }
            val label = when (action) {
                "ANSWER" -> "Answered"; "DECLINE" -> "Declined"; "LATER" -> "Texted, will call later"
                "MEETING" -> "Texted (meeting)"; "DRIVING" -> "Texted (driving)"; "ASK" -> "Asked who/why"
                "CUSTOM" -> if (text.isNullOrBlank()) null else "Texted a reply"
                else -> null
            }
            if (label != null) Store.addHandled(c, number, label)
        } catch (e: Exception) {
            Store.log(c, "$who: $action failed (${e.javaClass.simpleName})")
            if (smsFailed) {
                Notifier.smsFailed(c, number, action)
                return
            }
        }
        c.getSystemService(NotificationManager::class.java).cancel(Notifier.NID)
    }

    /** Sends from the SIM that received the call (dual SIM) when known, otherwise the default SIM. Logs the result. */
    @Suppress("DEPRECATION")
    fun sms(c: Context, to: String, text: String, force: Boolean = false, syncToVault: Boolean = true): Boolean {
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
            if (syncToVault) CloudLog.recordOutgoingSms(c, to, text, System.currentTimeMillis())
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
