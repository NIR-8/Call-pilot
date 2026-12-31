package com.pickup.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Telephony

/** Logs incoming SMS to the Vault. The phone's Messages app shows them. */
class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        if (context.checkSelfPermission(android.Manifest.permission.RECEIVE_SMS) != PackageManager.PERMISSION_GRANTED) return
        val messages = try { Telephony.Sms.Intents.getMessagesFromIntent(intent) } catch (_: Exception) { return }
        if (messages.isEmpty()) return
        val grouped = messages.groupBy { it.originatingAddress.orEmpty() }
        for ((address, parts) in grouped) {
            val body = parts.sortedBy { it.timestampMillis }.joinToString("") { it.messageBody.orEmpty() }
            val receivedAt = parts.minOfOrNull { it.timestampMillis } ?: System.currentTimeMillis()
            if (address.isBlank() || body.isBlank()) continue
            CloudLog.recordIncomingSms(context, address, body, receivedAt)
        }
    }
}
