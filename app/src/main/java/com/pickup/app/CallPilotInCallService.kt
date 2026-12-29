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

    fun findCall(number: String): Call? {
        fun digits(value: String) = value.filter { it.isDigit() }.takeLast(10)
        val wanted = digits(number)
        if (wanted.isEmpty()) return null
        return calls.firstOrNull {
            val actual = digits(it.details?.handle?.schemeSpecificPart.orEmpty())
            actual.isNotEmpty() && actual == wanted &&
                it.state != Call.STATE_DISCONNECTED && it.state != Call.STATE_DISCONNECTING
        }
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
        // A restarted process has no Telecom Call objects yet. Remove an orphaned
        // ongoing-call notification; onCallAdded will publish it again if needed.
        getSystemService(NotificationManager::class.java).cancel(CALL_NOTIFICATION_ID)
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CALL_CHANNEL, "Ongoing calls", NotificationManager.IMPORTANCE_HIGH))
        }
    }

    private fun pending(action: String, call: Call): PendingIntent {
        val number = call.details.handle?.schemeSpecificPart.orEmpty()
        val intent = Intent(this, ActionReceiver::class.java).setAction(action).putExtra("number", number)
        return PendingIntent.getBroadcast(this, 31 * action.hashCode() + number.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun showCallNotification(call: Call?) {
        val manager = getSystemService(NotificationManager::class.java)
        if (call == null) {
            manager.cancel(CALL_NOTIFICATION_ID)
            try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Exception) { }
            return
        }
        if (call.state != Call.STATE_RINGING) {
            try { manager.cancel(Notifier.NID) } catch (_: Exception) { }
        }
        val number = call.details.handle?.schemeSpecificPart?.takeIf { it.isNotBlank() } ?: "Unknown caller"
        val open = PendingIntent.getActivity(this, 6150,
            Intent(this, InCallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val person = Person.Builder().setName(Notifier.name(this, number)).setImportant(true).build()
        val ongoing = call.state != Call.STATE_RINGING
        val decline = pending("DECLINE", call)
        val style = if (ongoing) Notification.CallStyle.forOngoingCall(person, decline)
            else Notification.CallStyle.forIncomingCall(person, decline, pending("ANSWER", call))
        val title = Notifier.name(this, number)
        val text = if (ongoing) "Call in progress" else "Incoming call"
        val native = Notification.Builder(this, CALL_CHANNEL)
            .setSmallIcon(android.R.drawable.sym_action_call)
            .setContentTitle(title).setContentText(text)
            .setCategory(Notification.CATEGORY_CALL).setOngoing(true).setOnlyAlertOnce(true)
            .setContentIntent(open).setStyle(style)
        if (!ongoing) native.setFullScreenIntent(open, true)
        val notification = try {
            native.build()
        } catch (_: Exception) {
            NotificationCompat.Builder(this, CALL_CHANNEL)
                .setSmallIcon(android.R.drawable.sym_action_call)
                .setContentTitle(title).setContentText(text)
                .setCategory(NotificationCompat.CATEGORY_CALL).setOngoing(true)
                .setOnlyAlertOnce(true).setContentIntent(open)
                .addAction(0, if (ongoing) "End call" else "Answer",
                    pending(if (ongoing) "DECLINE" else "ANSWER", call))
                .build()
        }
        try {
            if (Build.VERSION.SDK_INT >= 29)
                startForeground(CALL_NOTIFICATION_ID, notification,
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL)
            else startForeground(CALL_NOTIFICATION_ID, notification)
        } catch (e: Exception) {
            // Keep a visible, actionable fallback even on devices that reject FGS promotion.
            try {
                val fallback = NotificationCompat.Builder(this, CALL_CHANNEL)
                    .setSmallIcon(android.R.drawable.sym_action_call)
                    .setContentTitle(title).setContentText(text)
                    .setCategory(NotificationCompat.CATEGORY_CALL).setOngoing(true)
                    .setOnlyAlertOnce(true).setContentIntent(open)
                    .addAction(0, if (ongoing) "End call" else "Answer",
                        pending(if (ongoing) "DECLINE" else "ANSWER", call))
                    .build()
                manager.notify(CALL_NOTIFICATION_ID, fallback)
            } catch (_: Exception) { }
            Store.log(this, "Call notification foreground start failed: ${e.javaClass.simpleName}")
        }
    }

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        CallSession.calls.addIfAbsent(call)
        CallSession.refreshCurrent()
        showCallNotification(CallSession.currentCall)
        call.registerCallback(object : Call.Callback() {
            override fun onStateChanged(call: Call, state: Int) {
                if (state != Call.STATE_RINGING) {
                    try { getSystemService(NotificationManager::class.java).cancel(Notifier.NID) } catch (_: Exception) { }
                }
                if (state == Call.STATE_DISCONNECTED || state == Call.STATE_DISCONNECTING) {
                    CallSession.calls.remove(call)
                }
                CallSession.refreshCurrent()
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
        showCallNotification(CallSession.currentCall)
    }

    override fun onDestroy() {
        if (CallSession.service === this) CallSession.service = null
        if (CallSession.calls.isEmpty()) {
            getSystemService(NotificationManager::class.java).cancel(CALL_NOTIFICATION_ID)
            try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Exception) { }
        }
        super.onDestroy()
    }
}