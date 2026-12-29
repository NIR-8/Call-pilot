package com.pickup.app

import android.app.NotificationManager
import android.content.*
import android.content.ContentValues
import android.provider.Telephony
import android.telephony.SmsMessage
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput

/** Handles call actions and verified SMS send/delivery callbacks. */
class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val number = i.getStringExtra("number") ?: return
        if (i.action == "SMS_SENT" || i.action == "SMS_DELIVERED") {
            val prefs = c.getSharedPreferences("callpilot_messages", Context.MODE_PRIVATE)
            val messageId = i.getLongExtra("message_id", -1L)
            val messageKey = i.getStringExtra("message_key") ?: "$messageId"
            val part = i.getIntExtra("part_index", 0)
            val partCount = i.getIntExtra("part_count", 1).coerceAtLeast(1)
            val success = resultCode == android.app.Activity.RESULT_OK

            if (i.action == "SMS_SENT") {
                val partState = if (success) "sent" else "failed"
                prefs.edit().putString("sms_sent_${messageKey}_$part", partState).apply()
                if (messageId > 0L) {
                    try {
                        val values = ContentValues()
                        if (success) {
                            values.put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_SENT)
                            values.put(Telephony.Sms.STATUS, Telephony.Sms.STATUS_PENDING)
                            val currentType = c.contentResolver.query(Telephony.Sms.CONTENT_URI,
                                arrayOf(Telephony.Sms.TYPE), "${Telephony.Sms._ID}=?",
                                arrayOf(messageId.toString()), null)?.use { cur -> if (cur.moveToFirst()) cur.getInt(0) else -1 } ?: -1
                            if (currentType != Telephony.Sms.MESSAGE_TYPE_FAILED) {
                                c.contentResolver.update(Telephony.Sms.CONTENT_URI, values,
                                    "${Telephony.Sms._ID}=?", arrayOf(messageId.toString()))
                            }
                        } else {
                            values.put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_FAILED)
                            values.put(Telephony.Sms.STATUS, Telephony.Sms.STATUS_FAILED)
                            c.contentResolver.update(Telephony.Sms.CONTENT_URI, values,
                                "${Telephony.Sms._ID}=?", arrayOf(messageId.toString()))
                        }
                    } catch (_: Exception) { }
                }
                val sentParts = (0 until partCount).map { prefs.getString("sms_sent_${messageKey}_$it", null) }
                if (sentParts.all { it == "sent" } &&
                    !prefs.getBoolean("sms_cloud_logged_$messageKey", false)) {
                    val body = i.getStringExtra("message_body").orEmpty()
                    val sentAt = i.getLongExtra("sent_at", System.currentTimeMillis())
                    if (body.isNotBlank()) {
                        try { CloudLog.recordOutgoingSms(c, number, body, sentAt) } catch (_: Exception) { }
                    }
                    prefs.edit().putBoolean("sms_cloud_logged_$messageKey", true).apply()
                }
                if (sentParts.any { it == "failed" }) {
                    Store.log(c, "SMS send failed to $number (part $part)")
                } else if (sentParts.all { it == "sent" }) {
                    Store.log(c, "SMS sent to $number")
                }
                return
            }

            // RESULT_OK only means a status report arrived; the TP-Status value is authoritative.
            val pdu = i.getByteArrayExtra("pdu")
            val format = i.getStringExtra("format") ?: "3gpp"
            val reportStatus = try {
                if (!success || pdu == null) null
                else SmsMessage.createFromPdu(pdu, format)?.status
            } catch (_: Exception) { null }
            val partState = when {
                !success -> "failed"
                reportStatus == null -> "pending"
                reportStatus in 0x00..0x1F -> "delivered"
                reportStatus in 0x20..0x3F -> "pending"
                else -> "failed"
            }
            prefs.edit().putString("sms_delivery_${messageKey}_$part", partState).apply()
            val deliveryParts = (0 until partCount).map {
                prefs.getString("sms_delivery_${messageKey}_$it", null)
            }
            val aggregate = when {
                deliveryParts.any { it == "failed" } -> "failed"
                deliveryParts.all { it == "delivered" } -> "delivered"
                else -> "pending"
            }
            if (messageId > 0L) {
                prefs.edit().putString("delivery_status_$messageId", aggregate).apply()
                // Provider writes are best-effort; the local verified aggregate drives the UI.
                try {
                    val values = ContentValues().apply {
                        put(Telephony.Sms.STATUS, when (aggregate) {
                            "delivered" -> Telephony.Sms.STATUS_COMPLETE
                            "failed" -> Telephony.Sms.STATUS_FAILED
                            else -> Telephony.Sms.STATUS_PENDING
                        })
                    }
                    c.contentResolver.update(Telephony.Sms.CONTENT_URI, values,
                        "${Telephony.Sms._ID}=?", arrayOf(messageId.toString()))
                } catch (_: Exception) { }
            }
            Store.log(c, when (aggregate) {
                "delivered" -> "SMS delivered to $number"
                "failed" -> "SMS delivery failed to $number"
                else -> "SMS delivery report pending for $number"
            })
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