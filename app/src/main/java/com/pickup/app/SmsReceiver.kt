package com.pickup.app

import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Telephony

/** Receives carrier SMS. SMS_DELIVER is the default-app delivery path; SMS_RECEIVED remains for legacy Vault logging. */
class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION &&
            action != Telephony.Sms.Intents.SMS_DELIVER_ACTION) return
        if (context.checkSelfPermission(android.Manifest.permission.RECEIVE_SMS) != PackageManager.PERMISSION_GRANTED) return
        val messages = try { Telephony.Sms.Intents.getMessagesFromIntent(intent) } catch (_: Exception) { return }
        if (messages.isEmpty()) return
        val grouped = messages.groupBy { it.originatingAddress.orEmpty() }
        for ((address, parts) in grouped) {
            val body = parts.sortedBy { it.timestampMillis }.joinToString("") { it.messageBody.orEmpty() }
            val receivedAt = parts.minOfOrNull { it.timestampMillis } ?: System.currentTimeMillis()
            if (address.isBlank() || body.isBlank()) continue
            if (action == Telephony.Sms.Intents.SMS_DELIVER_ACTION) {
                try {
                    val values = ContentValues().apply {
                        put(Telephony.Sms.ADDRESS, address)
                        put(Telephony.Sms.BODY, body)
                        put(Telephony.Sms.DATE, receivedAt)
                        put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX)
                        put(Telephony.Sms.READ, 0)
                    }
                    context.contentResolver.insert(Telephony.Sms.Inbox.CONTENT_URI, values)
                } catch (_: Exception) { }
            }
            // SMS_RECEIVED is the path used when CallPilot is not the default SMS app.
            // Notify on both delivery paths; the notification contains no message preview.
            Notifier.newSms(context, address, receivedAt)
            if (action == Telephony.Sms.Intents.SMS_DELIVER_ACTION ||
                !context.getSystemService(android.app.role.RoleManager::class.java).isRoleHeld(android.app.role.RoleManager.ROLE_SMS)) {
                CloudLog.recordIncomingSms(context, address, body, receivedAt)
            }
        }
    }
}
