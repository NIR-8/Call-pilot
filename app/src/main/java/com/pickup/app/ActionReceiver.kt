package com.pickup.app

import android.app.NotificationManager
import android.content.*
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput

/** Handles taps on the notification buttons (fallback to voice). */
class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val number = i.getStringExtra("number") ?: return
        if (i.action == "SMS_SENT") {
            Store.log(c, if (resultCode == android.app.Activity.RESULT_OK) "SMS sent to $number" else "SMS FAILED (code $resultCode) to $number")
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
