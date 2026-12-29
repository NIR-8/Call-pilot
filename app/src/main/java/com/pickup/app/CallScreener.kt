package com.pickup.app

import android.media.AudioManager
import android.app.NotificationManager
import android.provider.Settings
import android.content.Intent
import android.os.Build
import android.telecom.Call
import android.telecom.CallScreeningService
import android.telecom.PhoneAccountHandle
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat

/** On every incoming call: VIP / repeat callers ring through, schedules auto-reply, others are announced with notification actions. */
class CallScreener : CallScreeningService() {
    private var responded = false

    private fun respond(d: Call.Details, r: CallResponse) {
        if (responded) return
        responded = true
        respondToCall(d, r)
    }

    private fun ringOut() = true

    /** Alarm audio may bypass DND only when the user granted policy access and permits alarms. */
    private fun canPlayVipAlarm(): Boolean {
        return try {
            val audio = getSystemService(AudioManager::class.java)
            if (audio.ringerMode != AudioManager.RINGER_MODE_VIBRATE) return false
            val manager = getSystemService(NotificationManager::class.java)
            val filter = manager.currentInterruptionFilter
            if (filter == NotificationManager.INTERRUPTION_FILTER_ALL) return true
            if (filter == NotificationManager.INTERRUPTION_FILTER_ALARMS) return true
            if (filter != NotificationManager.INTERRUPTION_FILTER_PRIORITY ||
                !manager.isNotificationPolicyAccessGranted) return false
            (manager.notificationPolicy.priorityCategories and
                NotificationManager.Policy.PRIORITY_CATEGORY_ALARMS) != 0
        } catch (_: Exception) { false }
    }

    private fun startVipAlarm(): Boolean {
        if (!canPlayVipAlarm()) return false
        // The alarm must be stoppable when the call is answered. Without Phone state
        // permission and the default Phone role, fail closed and preserve system vibration.
        val canObserveCall = ContextCompat.checkSelfPermission(
            this, android.Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED &&
            try { getSystemService(android.app.role.RoleManager::class.java)
                ?.isRoleHeld(android.app.role.RoleManager.ROLE_DIALER) == true } catch (_: Exception) { false }
        if (!canObserveCall) {
            Store.log(this, "VIP alarm skipped: make CallPilot the default Phone app and grant Phone state permission.")
            return false
        }
        return try {
            ContextCompat.startForegroundService(this, Intent(this, VipRingtoneService::class.java))
            true
        } catch (e: Exception) {
            Store.log(this, "VIP alarm ringtone could not start: ${e.javaClass.simpleName}")
            false
        }
    }

    /** Never speak over a silent/vibrate phone or while Android Do Not Disturb is active. */
    // Keep this check fail-closed: if the device's audio policy cannot be read, preserve ringing only.
    private fun announcementAllowed(): Boolean {
        return try {
            val audio = getSystemService(AudioManager::class.java)
            audio.ringerMode == AudioManager.RINGER_MODE_NORMAL &&
                Settings.Global.getInt(contentResolver, "zen_mode", 0) == 0
        } catch (_: Exception) { false }
    }

    /** Handled calls either ring out silently (no busy tone; carrier voicemail can pick up) or are rejected (busy tone). */
    private fun declineResponse(skipNotification: Boolean = false): CallResponse {
        val b = CallResponse.Builder()
        if (ringOut()) b.setSilenceCall(true) else b.setDisallowCall(true).setRejectCall(true)
        if (skipNotification) b.setSkipNotification(true)
        return b.build()
    }
    private fun subId(h: PhoneAccountHandle?): Int? = try {
        if (h == null || Build.VERSION.SDK_INT < 30) null
        else getSystemService(TelephonyManager::class.java).createForPhoneAccountHandle(h)?.subscriptionId
            ?.takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }
    } catch (e: Exception) { null }

    override fun onScreenCall(details: Call.Details) {
        responded = false
        try {
            screen(details)
        } catch (e: Exception) {
            Store.log(this, "Screening error: ${e.javaClass.simpleName} ${e.message ?: ""}")
            try { respond(details, CallResponse.Builder().build()) } catch (e2: Exception) { }
        }
    }

    private fun screen(details: Call.Details) {
        val allow = CallResponse.Builder().build()
        if (details.callDirection != Call.Details.DIRECTION_INCOMING) { respond(details, allow); return }
        if (!Store.flag(this, "enabled", true)) {
            Store.log(this, "Incoming call ignored: CallPilot is switched OFF")
            respond(details, allow); return
        }
        val number = details.handle?.schemeSpecificPart ?: "Unknown"
        // Some Android/OEM PHONE_STATE broadcasts omit EXTRA_INCOMING_NUMBER.
        // Seed the missed-call detector from the screening callback as a fallback.
        if (number.isNotBlank() && number != "Unknown") {
            val pendingPrefs = Store.sp(this)
            val pendingNumber = pendingPrefs.getString("miss_pending_number", "").orEmpty()
            if (pendingNumber.isBlank() || Store.key(pendingNumber) != Store.key(number)) {
                pendingPrefs.edit()
                    .putString("miss_pending_number", number)
                    .putLong("miss_pending_since", System.currentTimeMillis())
                    .putInt("miss_pending_ringer", getSystemService(android.media.AudioManager::class.java).ringerMode)
                    .apply()
            }
        }
        Store.log(this, "Incoming call from ${Notifier.name(this, number)}")
        if (Store.isBlocked(this, number)) {
            Store.markScreened(this, number)
            Store.addHandled(this, number, "Blocked number")
            Store.log(this, "  -> blocked number rejected")
            respond(details, CallResponse.Builder().setDisallowCall(true).setRejectCall(true).setSkipNotification(true).build())
            return
        }
        val k = Store.key(number)
        val seen = Store.seenRecently(this, k, 180_000L)
        val sub = subId(details.accountHandle)
        if (sub != null) Store.rememberSub(this, k, sub)

        if (Store.flag(this, "vipring", true) && Store.isVip(this, number)) {
            Store.log(this, "  -> VIP call bypassed call screening")
            if (Store.flag(this, "viptext", true)) {
                val vSch = Store.activeSchedule(this)
                if (vSch != null && vSch != 1 && Store.shouldTextVip(this, k)) {
                    val queued = Actions.sms(this, number, Store.text(this, "s${vSch}_msg", Strings.working(this)), true)
                    if (queued) Store.markScreened(this, number)
                    Store.log(this, if (queued) "  -> VIP courtesy SMS queued" else "  ! VIP courtesy SMS could not be queued")
                }
            }
            val phoneState = try { getSystemService(TelephonyManager::class.java).callState } catch (_: Exception) { TelephonyManager.CALL_STATE_IDLE }
            val vibrateMode = getSystemService(AudioManager::class.java).ringerMode == AudioManager.RINGER_MODE_VIBRATE
            if (phoneState == TelephonyManager.CALL_STATE_OFFHOOK) {
                Store.log(this, "  -> VIP call arrived during another active call; preserving normal call-waiting behavior")
                respond(details, allow)
            } else if (vibrateMode && startVipAlarm()) {
                // Do not silence the carrier path: the alarm service starts asynchronously and may still fail.
                // In vibrate mode this preserves the device's original vibration as a safe fallback.
                respond(details, allow)
                Store.log(this, "  -> VIP alarm ringtone requested; system vibration fallback preserved")
            } else {
                if (vibrateMode) Store.log(this, "  -> VIP system vibration preserved; alarm playback unavailable or blocked by Do Not Disturb")
                respond(details, allow)
            }
            return
        }
        if (Store.flag(this, "repeat", true) && seen) {
            Store.log(this, "  -> called again within 3 min, rang normally")
            respond(details, allow); return
        }
        // A call arriving while another call is already active is a separate busy-line case.
        // Let Android/carrier call-waiting behavior proceed; only send the configured courtesy SMS.
        val phoneState = try { getSystemService(TelephonyManager::class.java).callState } catch (e: Exception) { TelephonyManager.CALL_STATE_IDLE }
        if (phoneState == TelephonyManager.CALL_STATE_OFFHOOK && Store.flag(this, "reply_busyline", true)) {
            val msg = if (Store.isCoworker(this, number)) Store.coworkerReply(this, "busy")
                else Store.text(this, "busyline_msg", "I'm already on another call. I'll call you back as soon as I'm free.")
            val queued = Actions.sms(this, number, msg)
            if (queued) Store.markScreened(this, number)
            Store.addHandled(this, number, if (queued) "Busy line: reply queued" else "Busy line: SMS failed")
            Store.log(this, if (queued) "  -> already on another call: busy-line reply queued" else "  ! busy-line SMS could not be queued")
            respond(details, allow)
            return
        }

        if (Store.busyUntil(this) > System.currentTimeMillis()) {
            val vm = Store.sp(this).getInt("busy_voice_mins", 0)
            Store.noteBusyCaller(this, number)
            val shouldText = Store.shouldTextBusy(this, k)
            val queued = if (shouldText) {
                val custom = Store.sp(this).getString("busy_custom", "") ?: ""
                val reply = if (Store.isCoworker(this, number)) Store.coworkerReply(this, "busy")
                    else if (custom.isNotBlank()) custom else if (vm > 0) Strings.callAfter(this, Store.busyLeftMinutes(this)) else Store.text(this, "busy_msg", Strings.working(this))
                Actions.sms(this, number, reply)
            } else false
            if (!shouldText || queued) Store.markScreened(this, number)
            Store.addHandled(this, number, when {
                queued -> "Busy mode: reply queued"
                shouldText -> "Busy mode: SMS failed"
                else -> "Busy mode: reply cooldown"
            })
            Store.log(this, if (ringOut()) {
                if (queued) "  -> busy mode: reply queued, rang out silently" else "  -> busy mode: rang out silently"
            } else {
                if (queued) "  -> busy mode: reply queued and declined" else "  -> busy mode: declined"
            })
            respond(details, declineResponse())
            return
        }
        val sch = Store.activeSchedule(this)
        if (sch != null) {
            val shouldText = Store.flag(this, "s${sch}_text", true)
            val cooldownAllowed = shouldText && Store.shouldTextAutoReply(this, number)
            val queued = if (cooldownAllowed) Actions.sms(this, number, Store.text(this, "s${sch}_msg", if (sch == 1) Strings.sleeping(this) else Strings.working(this))) else false
            val sn = Store.sp(this).getString("s${sch}_name", "")?.takeIf { it.isNotBlank() } ?: "schedule $sch"
            // Suppress the call-log fallback when the schedule intentionally handled
            // the call (SMS off, cooldown active, or SMS accepted). If submission fails,
            // release the reservation and let the missed-call fallback try once.
            if (!shouldText || !cooldownAllowed || queued) Store.markScreened(this, number)
            else if (!queued) Store.clearAutoReplyCooldown(this, number)
            val detail = when {
                !shouldText -> "SMS off"
                !cooldownAllowed -> "SMS cooldown"
                queued -> "reply queued"
                else -> "SMS failed"
            }
            Store.addHandled(this, number, "Auto: $sn ($detail)")
            Store.log(this, "  -> auto-handled by $sn ($detail)" + if (ringOut()) " (rang out silently)" else "")
            respond(details, declineResponse())
            return
        }
        if (Store.flag(this, "blockunknown", false) && Notifier.hasContactAccess(this) && Notifier.lookup(this, number) == null) {
            Store.markScreened(this, number)
            Store.addHandled(this, number, "Not in contacts")
            Store.log(this, "  -> auto-declined (not in contacts)" + if (ringOut()) " (rang out silently)" else "")
            respond(details, declineResponse(true))
            return
        }

        // Leave the carrier ringtone audible. Announcement is supplemental, never a replacement.
        if (!announcementAllowed()) {
            Store.log(this, "  -> announcement suppressed (silent/vibrate or Do Not Disturb); normal ringing preserved")
            respond(details, allow); return
        }
        if (!Notifier.canShow(this)) {
            Store.log(this, "  ! Notifications are disabled; allowing normal ringing")
            respond(details, allow); return
        }
        // Use the imported track as the sole ringtone only when the user selected one.
        // Without a selection, preserve Android normal ringing.
        val selectedRingtone = AnnouncementMusic.choose(this)
        val canWatchCallState = ContextCompat.checkSelfPermission(this, android.Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        val customRingtone = selectedRingtone != null && canWatchCallState
        if (selectedRingtone != null && !canWatchCallState) {
            Store.log(this, "  -> custom ringtone skipped: grant Phone state permission so CallPilot can stop it when the call ends")
        }
        // Start the caller announcement FIRST. If Android refuses, ring normally instead of leaving the call silent.
        try {
            val svc = Intent(this, AssistantService::class.java)
                .putExtra("number", number)
                .putExtra("custom_ringtone", customRingtone)
                .putExtra("ringtone_uri", selectedRingtone?.first?.toString().orEmpty())
            try { ContextCompat.startForegroundService(this, svc) }
            catch (e0: Exception) { Store.log(this, "  ! Foreground start refused (${e0.javaClass.simpleName}), trying plain start"); startService(svc) }
        } catch (e: Exception) {
            Store.sp(this).edit().putString("voice_last", "blocked: ${e.javaClass.simpleName}").apply()
            Store.log(this, "  ! Caller announcement could not start (${e.javaClass.simpleName}); ringing normally")
            respond(details, allow); return
        }
        try {
            // Post the actionable notification before silencing; a failure must not strand the caller.
            Notifier.ask(this, number)
        } catch (e: Exception) {
            Store.log(this, "  ! Notification failed (${e.javaClass.simpleName}); allowing normal ringing")
            stopService(Intent(this, AssistantService::class.java))
            respond(details, allow)
            return
        }
        val response = if (customRingtone) CallResponse.Builder().setSilenceCall(true).build() else allow
        respond(details, response)
        Store.log(this, if (customRingtone) "  -> selected CallPilot ringtone only; voice announcement and notification actions ready" else "  -> normal ringing preserved; announcement and notification actions ready")
    }
}
