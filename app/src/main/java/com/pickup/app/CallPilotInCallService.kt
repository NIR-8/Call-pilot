package com.pickup.app

/** CallPilot is not the default dialer, so it holds no Telecom calls; actions fall back to TelecomManager. */
object CallSession {
    fun findCall(number: String): android.telecom.Call? = null
}
