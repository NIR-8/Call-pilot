package com.pickup.app

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.telephony.SmsManager

/** Handles Android's "respond via message" telecom action. */
class RespondViaMessageService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val address = intent?.data?.schemeSpecificPart?.substringBefore("?").orEmpty()
        val body = intent?.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        if (address.isNotBlank() && body.isNotBlank()) {
            try {
                val manager = if (android.os.Build.VERSION.SDK_INT >= 31) getSystemService(SmsManager::class.java) else SmsManager.getDefault()
                manager.sendMultipartTextMessage(address, null, manager.divideMessage(body), null, null)
            } catch (e: Exception) {
                Store.log(this, "  ! Respond-via-message SMS failed (${e.javaClass.simpleName})")
            }
        }
        stopSelf(startId)
        return START_NOT_STICKY
    }
}
