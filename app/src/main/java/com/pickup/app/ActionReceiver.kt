package com.pickup.app

import android.app.NotificationManager
import android.content.*
import android.content.ContentValues
import android.provider.Telephony
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput

/** Handles taps on the notification buttons (fallback to voice). */
class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val number = i.getStringExtra("number") ?: return
        if (i.action == "SMS_SENT" || i.action == "SMS_DELIVERED") {
            val messageId = i.getLongExtra("message_id", -1L)
            val success = resultCode == android.app.Activity.RESULT_OK
            if (messageId > 0L) {
                try {
                    val values = ContentValues()
                    if (i.action == "SMS_SENT") {
                        values.put(Telephony.Sms.TYPE, if (success) Telephony.Sms.MESSAGE_TYPE_SENT else Telephony.Sms.MESSAGE_TYPE_FAILED)
                        values.put(Telephony.Sms.STATUS, if (success) Telephony.Sms.STATUS_PENDING else Telephony.Sms.STATUS_FAILED)
                        if (success) {
                            // A failed multipart segment must remain failed if another segment later succeeds.
                            val currentType = c.contentResolver.query(Telephony.Sms.CONTENT_URI,
                                arrayOf(Telephony.Sms.TYPE), "${Telephony.Sms._ID}=?",
                                arrayOf(messageId.toString()), null)?.use { cur -> if (cur.moveToFirst()) cur.getInt(0) else -1 } ?: -1
                            if (currentType != Telephony.Sms.MESSAGE_TYPE_FAILED) {
                                c.contentResolver.update(Telephony.Sms.CONTENT_URI, values,
                                    "${Telephony.Sms._ID}=?", arrayOf(messageId.toString()))
                            }
                        } else c.contentResolver.update(Telephony.Sms.CONTENT_URI, values,
                            "${Telephony.Sms._ID}=?", arrayOf(messageId.toString()))
                    } else if (success) {
                        val currentStatus = c.contentResolver.query(Telephony.Sms.CONTENT_URI,
                            arrayOf(Telephony.Sms.STATUS), "${Telephony.Sms._ID}=?",
                            arrayOf(messageId.toString()), null)?.use { cur -> if (cur.moveToFirst()) cur.getInt(0) else Telephony.Sms.STATUS_NONE }
                            ?: Telephony.Sms.STATUS_NONE
                        if (currentStatus != Telephony.Sms.STATUS_FAILED) {
                            values.put(Telephony.Sms.STATUS, Telephony.Sms.STATUS_COMPLETE)
                            c.contentResolver.update(Telephony.Sms.CONTENT_URI, values,
                                "${Telephony.Sms._ID}=?", arrayOf(messageId.toString()))
                        }
                    } else {
                        values.put(Telephony.Sms.STATUS, Telephony.Sms.STATUS_FAILED)
                        c.contentResolver.update(Telephony.Sms.CONTENT_URI, values,
                            "${Telephony.Sms._ID}=?", arrayOf(messageId.toString()))
                    }
                } catch (_: Exception) { }
            }
            val event = if (i.action == "SMS_DELIVERED") {
                if (success) "SMS delivered to $number" else "SMS delivery failed (code $resultCode) to $number"
            } else {
                if (success) "SMS sent to $number" else "SMS FAILED (code $resultCode) to $number"
            }
            Store.log(c, event)
            return
        }
        if (i.action == "REMIND") {
            Notifier.channel(c)
            val n = NotificationCompat.Builder(c, Notifier.CH).setSmallIcon(android.R.drawable.sym_action_call)
                .setContentTitle("Call back ${Notifier.name(c, number)}").setAutoCancel(true).build()
            c.getSystemService(NotificationManager::class.java).notify(number.hashCode(), n)
            return
        }
        c.stopService(Intent(c, AssistantService::class.java))
        val text = RemoteInput.getResultsFromIntent(i)?.getCharSequence("text")?.toString()
        Actions.run(c, i.action ?: return, number, text)
    }
}
