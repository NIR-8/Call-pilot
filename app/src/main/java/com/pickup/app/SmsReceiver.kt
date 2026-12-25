package com.pickup.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony

/** Captures incoming SMS only when the user has granted RECEIVE_SMS and connected Vault. */
class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        if (context.checkSelfPermission(android.Manifest.permission.RECEIVE_SMS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        val messages = try { Telephony.Sms.Intents.getMessagesFromIntent(intent) } catch (_: Exception) { return }
        if (messages.isEmpty()) return
        val grouped = messages.groupBy { it.originatingAddress.orEmpty() }
        for ((address, parts) in grouped) {
            val body = parts.sortedBy { it.timestampMillis }.joinToString("") { it.messageBody.orEmpty() }
            val receivedAt = parts.minOfOrNull { it.timestampMillis } ?: System.currentTimeMillis()
            if (address.isNotBlank() && body.isNotBlank()) CloudLog.recordIncomingSms(context, address, body, receivedAt)
        }
    }
}
