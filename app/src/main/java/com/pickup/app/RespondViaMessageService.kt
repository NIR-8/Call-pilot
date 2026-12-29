package com.pickup.app

import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.provider.Telephony
import android.telephony.SmsManager
import android.telephony.SubscriptionManager

/**
 * Handles Telecom's RESPOND_VIA_MESSAGE action.
 *
 * Sends through the active default SMS subscription and routes every part through
 * the same sent/delivery callback path used by the in-app composer.
 */
class RespondViaMessageService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val address = intent?.data?.schemeSpecificPart?.substringBefore("?").orEmpty().trim()
        val body = intent?.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty().trim()
        if (address.isNotBlank() && body.isNotBlank()) {
            send(address, body)
        } else {
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun send(address: String, body: String) {
        try {
            val subId = SubscriptionManager.getDefaultSmsSubscriptionId()
            val manager = if (subId >= 0) {
                if (Build.VERSION.SDK_INT >= 31) getSystemService(SmsManager::class.java).createForSubscriptionId(subId)
                else SmsManager.getSmsManagerForSubscriptionId(subId)
            } else {
                if (Build.VERSION.SDK_INT >= 31) getSystemService(SmsManager::class.java)
                else SmsManager.getDefault()
            }
            val parts = manager.divideMessage(body)
            val now = System.currentTimeMillis()
            val row = try {
                contentResolver.insert(Telephony.Sms.Outbox.CONTENT_URI, ContentValues().apply {
                    put(Telephony.Sms.ADDRESS, address)
                    put(Telephony.Sms.BODY, body)
                    put(Telephony.Sms.DATE, now)
                    put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_OUTBOX)
                    put(Telephony.Sms.STATUS, Telephony.Sms.STATUS_PENDING)
                    put(Telephony.Sms.READ, 1)
                })
            } catch (_: Exception) { null }
            val messageId = row?.lastPathSegment?.toLongOrNull() ?: -1L
            val key = "respond-$now-$messageId"
            val sent = ArrayList<PendingIntent>(parts.size)
            val delivered = ArrayList<PendingIntent>(parts.size)
            parts.indices.forEach { part ->
                val callback = "$key-$part"
                val sentIntent = Intent(this, ActionReceiver::class.java)
                    .setAction("SMS_SENT")
                    .setData(Uri.parse("callpilot://sms-callback/$callback/sent"))
                    .putExtra("number", address)
                    .putExtra("message_id", messageId)
                    .putExtra("message_key", key)
                    .putExtra("part_index", part)
                    .putExtra("part_count", parts.size)
                    .putExtra("message_body", body)
                    .putExtra("sent_at", now)
                val deliveryIntent = Intent(this, ActionReceiver::class.java)
                    .setAction("SMS_DELIVERED")
                    .setData(Uri.parse("callpilot://sms-callback/$callback/delivered"))
                    .putExtra("number", address)
                    .putExtra("message_id", messageId)
                    .putExtra("message_key", key)
                    .putExtra("part_index", part)
                    .putExtra("part_count", parts.size)
                sent += PendingIntent.getBroadcast(
                    this, 0, sentIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                delivered += PendingIntent.getBroadcast(
                    this, 0, deliveryIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                )
            }
            if (parts.size > 1) {
                manager.sendMultipartTextMessage(address, null, parts, sent, delivered)
            } else {
                manager.sendTextMessage(address, null, body, sent.first(), delivered.first())
            }
        } catch (_: Exception) {
            // The service has no interactive surface. The caller can retry from the thread.
        } finally {
            stopSelf()
        }
    }
}
