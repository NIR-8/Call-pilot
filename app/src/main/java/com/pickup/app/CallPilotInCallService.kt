package com.pickup.app

import android.telecom.Call
import android.telecom.InCallService

/** Process-local bridge between Telecom's bound service and the visible in-call screen. */
object CallSession {
    @Volatile var currentCall: Call? = null
    @Volatile var service: CallPilotInCallService? = null
}

class CallPilotInCallService : InCallService() {
    override fun onCreate() {
        super.onCreate()
        CallSession.service = this
    }
    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        CallSession.currentCall = call
        call.registerCallback(object : Call.Callback() {
            override fun onStateChanged(call: Call, state: Int) {
                if (state == Call.STATE_DISCONNECTED) CallSession.currentCall = null
            }
        })
        try {
            startActivity(android.content.Intent(this, InCallActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP))
        } catch (_: Exception) { }
    }
    override fun onCallRemoved(call: Call) {
        super.onCallRemoved(call)
        if (CallSession.currentCall === call) CallSession.currentCall = null
    }
    override fun onDestroy() {
        if (CallSession.service === this) CallSession.service = null
        super.onDestroy()
    }
}
