package com.pickup.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Person
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.telecom.Call
import android.telecom.InCallService
import androidx.core.app.NotificationCompat
import java.util.concurrent.CopyOnWriteArrayList

/** Tracks every live Telecom call so call-waiting transitions never hide an active call. */
object CallSession {
    val calls = CopyOnWriteArrayList<Call>()
    @Volatile var currentCall: Call? = null
    @Volatile var service: CallPilotInCallService? = null

    fun refreshCurrent() {
        val priority = listOf(Call.STATE_RINGING, Call.STATE_ACTIVE, Call.STATE_DIALING,
            Call.STATE_CONNECTING, Call.STATE_HOLDING)
        currentCall = priority.firstNotNullOfOrNull { wanted -> calls.firstOrNull { it.state == wanted } }
            ?: calls.firstOrNull { it.state != Call.STATE_DISCONNECTED && it.state != Call.STATE_DISCONNECTING }
    }
}

class CallPilotInCallService : InCallService() {
    companion object {
        private const val CALL_CHANNEL = "callpilot_ongoing_call"
        private const val CALL_NOTIFICATION_ID = 6150
    }

    override fun onCreate() {
        super.onCreate()
        CallSession.service = this
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CALL_CHANNEL, "Ongoing calls", NotificationManager.IMPORTANCE_HIGH))
        }
    }

    private fun pending(action: String, call: Call): PendingIntent {
        val number = call.details.handle?.schemeSpecificPart.orEmpty()
        val intent = Intent(this, ActionReceiver::class.java).setAction(action).putExtra("number", number)
        return PendingIntent.getBroadcast(this, action.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun showCallNotification(call: Call?) {
        val manager = getSystemService(NotificationManager::class.java)
        if (call == null) { manager.cancel(CALL_NOTIFICATION_ID); return }
        val number = call.details.handle?.schemeSpecificPart?.takeIf { it.isNotBlank() } ?: "Unknown caller"
        val open = PendingIntent.getActivity(this, 6150,
            Intent(this, InCallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = NotificationCompat.Builder(this, CALL_CHANNEL)
            .setSmallIcon(android.R.drawable.sym_action_call)
            .setContentTitle(Notifier.name(this, number))
            .setContentText(if (call.state == Call.STATE_RINGING) "Incoming call" else "Call in progress")
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open)
        if (Build.VERSION.SDK_INT >= 31) {
            val person = Person.Builder().setName(Notifier.name(this, number)).setImportant(true).build()
            val style = if (call.state == Call.STATE_RINGING) {
                Notification.CallStyle.forIncomingCall(person, pending("DECLINE", call), pending("ANSWER", call))
            } else {
                Notification.CallStyle.forOngoingCall(person, pending("DECLINE", call))
            }
            val native = Notification.Builder(this, CALL_CHANNEL)
                .setSmallIcon(android.R.drawable.sym_action_call)
                .setContentTitle(Notifier.name(this, number))
                .setContentText(if (call.state == Call.STATE_RINGING) "Incoming call" else "Call in progress")
                .setCategory(Notification.CATEGORY_CALL).setOngoing(true)
                .setContentIntent(open).setStyle(style)
            if (call.state == Call.STATE_RINGING) native.setFullScreenIntent(open, true)
            manager.notify(CALL_NOTIFICATION_ID, native.build())
        } else {
            builder.addAction(0, "Return to call", open)
            manager.notify(CALL_NOTIFICATION_ID, builder.build())
        }
    }

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        CallSession.calls.addIfAbsent(call)
        CallSession.refreshCurrent()
        if (call.state != Call.STATE_RINGING) stopService(Intent(this, VipRingtoneService::class.java))
        showCallNotification(CallSession.currentCall)
        call.registerCallback(object : Call.Callback() {
            override fun onStateChanged(call: Call, state: Int) {
                if (state == Call.STATE_DISCONNECTED || state == Call.STATE_DISCONNECTING) {
                    CallSession.calls.remove(call)
                }
                CallSession.refreshCurrent()
                if (CallSession.calls.none { it.state == Call.STATE_RINGING }) {
                    stopService(Intent(this@CallPilotInCallService, VipRingtoneService::class.java))
                }
                showCallNotification(CallSession.currentCall)
            }
        })
        try {
            startActivity(Intent(this, InCallActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        } catch (_: Exception) { }
    }

    override fun onCallRemoved(call: Call) {
        super.onCallRemoved(call)
        CallSession.calls.remove(call)
        CallSession.refreshCurrent()
        if (CallSession.calls.none { it.state == Call.STATE_RINGING }) {
            stopService(Intent(this, VipRingtoneService::class.java))
        }
        showCallNotification(CallSession.currentCall)
    }

    override fun onDestroy() {
        if (CallSession.service === this) CallSession.service = null
        if (CallSession.calls.isEmpty()) getSystemService(NotificationManager::class.java).cancel(CALL_NOTIFICATION_ID)
        super.onDestroy()
    }
}