package com.pickup.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/** MMS delivery is intentionally not claimed as supported yet. Keeps the platform role endpoint explicit. */
class MmsDeliveryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Log.w("CallPilotMMS", "MMS delivery received; MMS decoding/storage is not implemented yet.")
    }
}
