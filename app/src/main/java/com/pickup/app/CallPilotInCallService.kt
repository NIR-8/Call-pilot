package com.pickup.app

import android.telecom.Call
import android.telecom.InCallService
import java.util.concurrent.CopyOnWriteArrayList

/** Tracks every live Telecom call so call-waiting transitions never hide an active call. */
object CallSession {
    val calls = CopyOnWriteArrayList<Call>()
    @Volatile var currentCall: Call? = null
    @Volatile var service: CallPilotInCallService? = null

    fun refreshCurrent() {
        val priority = listOf(Call.STATE_ACTIVE, Call.STATE_RINGING, Call.STATE_DIALING,
            Call.STATE_CONNECTING, Call.STATE_HOLDING)
        currentCall = priority.firstNotNullOfOrNull { wanted -> calls.firstOrNull { it.state == wanted } }
            ?: calls.firstOrNull { it.state != Call.STATE_DISCONNECTED && it.state != Call.STATE_DISCONNECTING }
    }
}

class CallPilotInCallService : InCallService() {
    override fun onCreate() {
        super.onCreate()
        CallSession.service = this
    }
    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        CallSession.calls.addIfAbsent(call)
        CallSession.refreshCurrent()
        call.registerCallback(object : Call.Callback() {
            override fun onStateChanged(call: Call, state: Int) {
                if (state == Call.STATE_DISCONNECTED || state == Call.STATE_DISCONNECTING) {
                    CallSession.calls.remove(call)
                }
                CallSession.refreshCurrent()
            }
        })
        try {
            startActivity(android.content.Intent(this, InCallActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP))
        } catch (_: Exception) { }
    }
    override fun onCallRemoved(call: Call) {
        super.onCallRemoved(call)
        CallSession.calls.remove(call)
        CallSession.refreshCurrent()
    }
    override fun onDestroy() {
        if (CallSession.service === this) CallSession.service = null
        super.onDestroy()
    }
}