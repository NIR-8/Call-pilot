package com.pickup.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/** MMS parsing/storage is not implemented; alert the owner and defer to the system Messages app. */
class MmsDeliveryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Log.w("CallPilotMMS", "MMS received; CallPilot cannot decode or store MMS yet.")
        Notifier.mmsUnsupported(context)
    }
}