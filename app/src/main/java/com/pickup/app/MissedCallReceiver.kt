package com.pickup.app

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.media.AudioManager
import android.os.Bundle
import android.provider.CallLog
import android.telephony.TelephonyManager

/**
 * Confirms the final call outcome from the system call log before sending a missed-call reply.
 * CallScreeningService also seeds the pending number because some Android builds omit
 * EXTRA_INCOMING_NUMBER from PHONE_STATE broadcasts.
 */
class MissedCallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
        val prefs = Store.sp(context)

        if (state == TelephonyManager.EXTRA_STATE_RINGING) {
            val number = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER).orEmpty()
            if (number.isNotBlank()) {
                val audio = context.getSystemService(AudioManager::class.java)
                prefs.edit()
                    .putString("miss_pending_number", number)
                    .putLong("miss_pending_since", System.currentTimeMillis())
                    .putInt("miss_pending_ringer", audio.ringerMode)
                    .apply()
            }
            return
        }
        // OFFHOOK covers answers from the system UI, headset and other dialers;
        // IDLE covers rejection, disconnect and missed calls. This receiver also
        // runs when AssistantService has already stopped.
        try { context.getSystemService(android.app.NotificationManager::class.java).cancel(Notifier.NID) }
        catch (_: Exception) { }
        if (state == TelephonyManager.EXTRA_STATE_OFFHOOK) return
        if (state != TelephonyManager.EXTRA_STATE_IDLE) return

        val number = prefs.getString("miss_pending_number", "").orEmpty()
        val since = prefs.getLong("miss_pending_since", 0L)
        val ringer = prefs.getInt("miss_pending_ringer", AudioManager.RINGER_MODE_NORMAL)
        if (number.isBlank() || since == 0L) return

        // Consume the pending call before starting async work; duplicate IDLE broadcasts cannot reply twice.
        prefs.edit().remove("miss_pending_number").remove("miss_pending_since")
            .remove("miss_pending_ringer").apply()

        if (!Store.flag(context, "enabled", true)) {
            Store.log(context, "Missed-call auto-reply skipped: CallPilot is OFF")
            return
        }
        if (context.checkSelfPermission(Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
            Store.log(context, "Missed-call reply skipped: grant Call history permission")
            return
        }

        val pending = goAsync()
        Thread {
            try {
                // OEM call-log providers can publish the completed call a little after IDLE.
                var callType: Int? = null
                for (attempt in 0 until 4) {
                    Thread.sleep(if (attempt == 0) 1800L else 700L)
                    callType = findCallType(context, number, since)
                    if (callType != null) break
                }

                if (callType == null) {
                    Store.log(context, "Could not confirm call outcome for ${number.takeLast(4)}; no SMS sent")
                    return@Thread
                }
                if (callType != CallLog.Calls.MISSED_TYPE) {
                    Store.log(context, "Call completed but was not missed; no auto-reply sent")
                    return@Thread
                }
                if (Store.wasScreened(context, number, since)) {
                    Store.log(context, "Missed-call auto-reply skipped: CallPilot already handled this call")
                    return@Thread
                }

                val silent = ringer == AudioManager.RINGER_MODE_SILENT ||
                    ringer == AudioManager.RINGER_MODE_VIBRATE
                val enabled = Store.flag(context, if (silent) "reply_silent" else "reply_missed", true)
                if (!enabled) {
                    Store.addHandled(context, number, if (silent) "Missed call (silent/vibrate)" else "Missed call")
                    Store.log(context, "Missed call recorded; automatic reply is off")
                    return@Thread
                }

                val message = if (Store.isCoworker(context, number)) {
                    Store.coworkerReply(context, if (silent) "silent" else "missed")
                } else {
                    val key = if (silent) "silent_msg" else "missed_msg"
                    val fallback = if (silent)
                        "Sorry, I couldn't answer your call because my phone was on silent or vibrate. I'll get back to you."
                    else "Sorry, I missed your call. I'll get back to you as soon as I can."
                    Store.text(context, key, fallback)
                }
                // Share a per-number 10-minute cooldown with scheduled auto-replies.
                if (!Store.shouldTextAutoReply(context, number)) {
                    Store.addHandled(context, number, if (silent) "Missed call (silent/vibrate): reply cooldown" else "Missed call: reply cooldown")
                    Store.log(context, "Missed-call auto-reply skipped: this number received an automatic reply within 10 minutes")
                    return@Thread
                }
                // Do not claim a reply was queued when Android rejected SMS submission.
                val reply = Store.personalizedReply(context, number, "missed", message)
                val submitted = Actions.sms(context, number, reply)
                if (!submitted) {
                    Store.clearAutoReplyCooldown(context, number)
                    Store.addHandled(context, number, if (silent) "Missed call (silent/vibrate): SMS submission failed" else "Missed call: SMS submission failed")
                    Store.log(context, "Missed-call auto-reply was not submitted; check SMS permission, SIM availability and SMS settings")
                    return@Thread
                }
                Store.addHandled(context, number, if (silent) "Missed call (silent/vibrate): reply queued" else "Missed call: reply queued")
                Store.log(context, if (silent) "Missed call while silent/vibrate: auto-reply queued" else "Unanswered call: auto-reply queued")
            } catch (e: Exception) {
                Store.log(context, "Missed-call check failed: ${e.javaClass.simpleName}")
            } finally {
                pending.finish()
            }
        }.start()
    }

    private fun findCallType(c: Context, number: String, since: Long): Int? {
        val projection = arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE)
        val args = Bundle().apply {
            putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, "${CallLog.Calls.DATE} >= ?")
            putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf((since - 10_000L).toString()))
            putStringArray(android.content.ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(CallLog.Calls.DATE))
            putInt(android.content.ContentResolver.QUERY_ARG_SORT_DIRECTION, android.content.ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
            putInt(android.content.ContentResolver.QUERY_ARG_LIMIT, 12)
        }
        val cursor: Cursor = c.contentResolver.query(CallLog.Calls.CONTENT_URI, projection, args, null) ?: return null
        cursor.use {
            var checked = 0
            while (it.moveToNext() && checked++ < 12) {
                val loggedNumber = it.getString(0).orEmpty()
                val type = it.getInt(1)
                val date = it.getLong(2)
                if (date >= since - 10_000L && sameNumber(number, loggedNumber)) return type
            }
        }
        return null
    }

    private fun sameNumber(a: String, b: String): Boolean {
        val x = a.filter { it.isDigit() }.takeLast(10)
        val y = b.filter { it.isDigit() }.takeLast(10)
        return x.isNotEmpty() && x == y
    }
}
