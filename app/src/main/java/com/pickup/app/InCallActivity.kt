package com.pickup.app

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.telecom.Call
import android.telecom.CallAudioState
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.*

/** Full-screen, touch-friendly call controls owned by CallPilot. */
class InCallActivity : Activity() {
    private lateinit var title: TextView
    private lateinit var state: TextView
    private lateinit var callerNumber: TextView
    private var finishPending = false
    private lateinit var answerButton: TextView
    private lateinit var declineButton: TextView
    private lateinit var keypadPanel: GridLayout
    private lateinit var muteButton: TextView
    private lateinit var speakerButton: TextView
    private lateinit var holdButton: TextView
    private lateinit var mergeButton: TextView
    private var proximityManager: SensorManager? = null
    private var proximityListener: SensorEventListener? = null
    private var proximityWakeLock: PowerManager.WakeLock? = null
    private var proximityNear: Boolean? = null
    private var speakerEnabled = false
    private var muted = false
    private var held = false
    private val handler = Handler(Looper.getMainLooper())
    private val refresh = object : Runnable {
        override fun run() { update(); handler.postDelayed(this, 500) }
    }
    private fun dp(v: Int) = (v * resources.displayMetrics.density + .5f).toInt()
    private fun pill(fill: Int, stroke: Int = 0) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(24).toFloat()
        setColor(fill)
        if (stroke != 0) setStroke(dp(1), stroke)
    }
    private fun text(value: String, size: Float, color: Int, bold: Boolean = false) =
        TextView(this).apply {
            text = value; textSize = size; gravity = Gravity.CENTER; setTextColor(color)
            if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
    private fun control(label: String, fill: Int = Color.rgb(43, 55, 72), action: () -> Unit) =
        TextView(this).apply {
            text = label; textSize = 14f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            background = pill(fill); isClickable = true; isFocusable = true
            minHeight = dp(58); setPadding(dp(10), dp(12), dp(10), dp(12))
            setOnClickListener { action() }
        }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        window.statusBarColor = Color.rgb(17, 27, 43)
        window.navigationBarColor = Color.rgb(17, 27, 43)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(34), dp(24), dp(24))
            setBackgroundColor(Color.rgb(17, 27, 43))
        }
        root.addView(text("CALLPILOT", 12f, Color.rgb(151, 171, 195), true),
            LinearLayout.LayoutParams(-1, dp(28)))
        val avatar = text("☎", 34f, Color.rgb(193, 244, 231), true).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(Color.rgb(35, 70, 78))
            }
        }
        root.addView(avatar, LinearLayout.LayoutParams(dp(88), dp(88)).apply {
            gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(34); bottomMargin = dp(20)
        })
        title = text("Call", 27f, Color.WHITE, true)
        callerNumber = text("", 14f, Color.rgb(151, 171, 195))
        state = text("Connecting…", 15f, Color.rgb(177, 193, 211))
        root.addView(title, LinearLayout.LayoutParams(-1, -2))
        root.addView(callerNumber, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) })
        root.addView(state, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        val spacer = View(this)
        root.addView(spacer, LinearLayout.LayoutParams(1, 0, 1f))

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
        }
        answerButton = control("Answer", Color.rgb(24, 150, 103)) {
            CallSession.currentCall?.let { if (it.state == Call.STATE_RINGING) it.answer(android.telecom.VideoProfile.STATE_AUDIO_ONLY) }
            update()
        }
        declineButton = control("Decline", Color.rgb(190, 58, 66)) {
            CallSession.currentCall?.let { if (it.state == Call.STATE_RINGING) it.reject(false, null) else it.disconnect() }
            update()
        }
        actions.addView(answerButton, LinearLayout.LayoutParams(0, dp(58), 1f).apply { rightMargin = dp(7) })
        actions.addView(declineButton, LinearLayout.LayoutParams(0, dp(58), 1f).apply { leftMargin = dp(7) })
        root.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) })

        val rowOne = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        muteButton = control("Mute") {
            val service = CallSession.service
            muted = !(service?.callAudioState?.isMuted ?: muted)
            service?.setMuted(muted); updateControls()
        }
        speakerButton = control("Audio: Earpiece") {
            cycleAudioRoute()
        }
        rowOne.addView(muteButton, LinearLayout.LayoutParams(0, dp(58), 1f).apply { rightMargin = dp(7) })
        rowOne.addView(speakerButton, LinearLayout.LayoutParams(0, dp(58), 1f).apply { leftMargin = dp(7) })
        root.addView(rowOne, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })

        val rowTwo = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        holdButton = control("Hold") {
            val call = CallSession.currentCall
            if (call?.state == Call.STATE_HOLDING) { call.unhold(); held = false }
            else if (call?.state == Call.STATE_ACTIVE) { call.hold(); held = true }
            updateControls()
        }
        rowTwo.addView(holdButton, LinearLayout.LayoutParams(0, dp(58), 1f).apply { rightMargin = dp(7) })
        rowTwo.addView(control("Keypad") {
            keypadPanel.visibility = if (keypadPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }, LinearLayout.LayoutParams(0, dp(58), 1f).apply { leftMargin = dp(7) })
        root.addView(rowTwo, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })

        val rowThree = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        rowThree.addView(control("Add call") {
            try { startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:"))) }
            catch (_: Exception) { Toast.makeText(this, "Dialer is unavailable", Toast.LENGTH_SHORT).show() }
        }, LinearLayout.LayoutParams(0, dp(52), 1f).apply { rightMargin = dp(7) })
        mergeButton = control("Merge calls") {
            val active = CallSession.currentCall
            val other = active?.conferenceableCalls?.firstOrNull()
            if (active != null && other != null) {
                try { active.conference(other) }
                catch (_: Exception) { Toast.makeText(this, "This carrier does not support merging these calls", Toast.LENGTH_LONG).show() }
            } else Toast.makeText(this, "No mergeable call is available", Toast.LENGTH_SHORT).show()
        }
        rowThree.addView(mergeButton, LinearLayout.LayoutParams(0, dp(52), 1f).apply { leftMargin = dp(7) })
        root.addView(rowThree, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })

        keypadPanel = GridLayout(this).apply { columnCount = 3; visibility = View.GONE }
        "123456789*0#".forEach { digit ->
            val key = control(digit.toString(), Color.rgb(34, 49, 68)) {}
            key.textSize = 21f
            key.setOnTouchListener { _, event ->
                val call = CallSession.currentCall
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> { call?.playDtmfTone(digit); true }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { call?.stopDtmfTone(); true }
                    else -> true
                }
            }
            keypadPanel.addView(key, GridLayout.LayoutParams().apply {
                width = 0; height = dp(48); columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                setMargins(dp(3), dp(3), dp(3), dp(3))
            })
        }
        root.addView(keypadPanel, LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
        update()
    }

    private fun routeName(route: Int): String = when (route) {
        CallAudioState.ROUTE_BLUETOOTH -> "Bluetooth"
        CallAudioState.ROUTE_SPEAKER -> "Speaker"
        CallAudioState.ROUTE_WIRED_HEADSET -> "Headset"
        else -> "Earpiece"
    }

    private fun cycleAudioRoute() {
        val service = CallSession.service ?: return
        val audio = service.callAudioState ?: return
        val routes = listOf(
            CallAudioState.ROUTE_BLUETOOTH,
            CallAudioState.ROUTE_WIRED_HEADSET,
            CallAudioState.ROUTE_SPEAKER,
            CallAudioState.ROUTE_EARPIECE
        ).filter { (audio.supportedRouteMask and it) != 0 }
        if (routes.isEmpty()) {
            Toast.makeText(this, "No alternate audio route is available", Toast.LENGTH_SHORT).show()
            return
        }
        val currentIndex = routes.indexOf(audio.route)
        val next = routes[(currentIndex + 1).mod(routes.size)]
        service.setAudioRoute(next)
        updateControls()
    }

    private fun updateControls() {
        muteButton.text = if (CallSession.service?.callAudioState?.isMuted == true) "Unmute" else "Mute"
        val route = CallSession.service?.callAudioState?.route ?: CallAudioState.ROUTE_EARPIECE
        speakerButton.text = "Audio: " + routeName(route)
        holdButton.text = if (CallSession.currentCall?.state == Call.STATE_HOLDING || held) "Resume" else "Hold"
        mergeButton.visibility = if (CallSession.currentCall?.conferenceableCalls?.isNotEmpty() == true) View.VISIBLE else View.INVISIBLE
    }

    private fun update() {
        val call = CallSession.currentCall
        if (call == null) {
            title.text = "Call ended"; state.text = " "
            callerNumber.text = ""
            applyProximityState()
            if (!finishPending) {
                finishPending = true
                handler.postDelayed({ if (!isFinishing) finish() }, 900)
            }
            return
        }
        val rawNumber = call.details?.handle?.schemeSpecificPart.orEmpty()
        title.text = if (rawNumber.isBlank()) "Unknown caller" else Notifier.name(this, rawNumber)
        callerNumber.text = if (rawNumber.isBlank() || title.text.toString() == rawNumber) "" else rawNumber
        val ringing = call.state == Call.STATE_RINGING
        answerButton.visibility = if (ringing) View.VISIBLE else View.GONE
        declineButton.text = if (ringing) "Decline" else "End call"
        state.text = when (call.state) {
            Call.STATE_RINGING -> "Incoming call"
            Call.STATE_DIALING -> "Calling…"
            Call.STATE_CONNECTING -> "Connecting…"
            Call.STATE_ACTIVE -> "Connected"
            Call.STATE_HOLDING -> "On hold"
            Call.STATE_DISCONNECTED -> "Call ended"
            else -> "Call"
        }
        updateControls()
        // The proximity reading may arrive before or after Telecom reports ACTIVE.
        // Re-apply the last sensor value whenever the call state changes.
        applyProximityState()
        if (call.state == Call.STATE_DISCONNECTED && !finishPending) {
            finishPending = true
            handler.postDelayed({ if (!isFinishing) finish() }, 900)
        }
    }

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        if (keyCode == android.view.KeyEvent.KEYCODE_VOLUME_DOWN ||
            keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP) {
            stopService(Intent(this, VipRingtoneService::class.java))
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun registerProximity() {
        val manager = getSystemService(SensorManager::class.java) ?: return
        val sensor = manager.getDefaultSensor(Sensor.TYPE_PROXIMITY) ?: return
        val power = getSystemService(PowerManager::class.java) ?: return
        if (!power.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) return
        proximityWakeLock = power.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "$packageName:call-proximity")
        val listener = object : SensorEventListener {
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
            override fun onSensorChanged(event: SensorEvent) {
                proximityNear = event.values.firstOrNull()?.let { it < sensor.maximumRange } == true
                applyProximityState()
            }
        }
        proximityManager = manager
        proximityListener = listener
        proximityNear = null
        manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
    }

    private fun applyProximityState() {
        val wakeLock = proximityWakeLock ?: return
        val shouldBlank = CallSession.currentCall?.state == Call.STATE_ACTIVE && proximityNear == true
        try {
            if (shouldBlank && !wakeLock.isHeld) wakeLock.acquire()
            else if (!shouldBlank && wakeLock.isHeld) wakeLock.release()
        } catch (_: Exception) { }
    }

    private fun unregisterProximity() {
        try { proximityListener?.let { proximityManager?.unregisterListener(it) } } catch (_: Exception) { }
        proximityListener = null
        proximityManager = null
        proximityNear = null
        try { proximityWakeLock?.let { if (it.isHeld) it.release() } } catch (_: Exception) { }
        proximityWakeLock = null
    }

    override fun onResume() { super.onResume(); registerProximity(); handler.post(refresh) }
    override fun onPause() { handler.removeCallbacks(refresh); unregisterProximity(); super.onPause() }
    override fun onDestroy() { handler.removeCallbacksAndMessages(null); unregisterProximity(); super.onDestroy() }
}
