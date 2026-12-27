package com.pickup.app

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.telecom.Call
import android.telecom.CallAudioState
import android.view.Gravity
import android.view.MotionEvent
import android.widget.*

/** Simple full-screen call controls owned by CallPilot when selected as the default dialer. */
class InCallActivity : Activity() {
    private lateinit var title: TextView
    private lateinit var state: TextView
    private lateinit var answerButton: Button
    private var speakerEnabled = false
    private lateinit var keypadPanel: GridLayout
    private val handler=Handler(Looper.getMainLooper())
    private val refresh=object:Runnable{override fun run(){update();handler.postDelayed(this,500)}}
    private fun dp(v:Int)=(v*resources.displayMetrics.density+.5f).toInt()
    private fun control(label:String, action:()->Unit)=Button(this).apply{text=label;isAllCaps=false;setOnClickListener{action()}}
    override fun onCreate(saved:Bundle?){super.onCreate(saved)
        val root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER;setPadding(dp(24),dp(30),dp(24),dp(24))}
        title=TextView(this).apply{textSize=28f;gravity=Gravity.CENTER}
        state=TextView(this).apply{textSize=16f;gravity=Gravity.CENTER;setPadding(0,dp(12),0,dp(24))}
        root.addView(title);root.addView(state)
        val answer = control("Answer"){ val c=CallSession.currentCall; if(c?.state==Call.STATE_RINGING)c.answer(android.telecom.VideoProfile.STATE_AUDIO_ONLY); update() }
        root.addView(answer)
        answerButton = answer
        root.addView(control("Mute / unmute"){val s=CallSession.service;s?.setMuted(!(s.callAudioState?.isMuted?:false))})
        root.addView(control("Speaker on / off"){ speakerEnabled = !speakerEnabled; CallSession.service?.setAudioRoute(if(speakerEnabled) CallAudioState.ROUTE_SPEAKER else CallAudioState.ROUTE_EARPIECE) })
        root.addView(control("Show keypad"){ keypadPanel.visibility = if (keypadPanel.visibility == android.view.View.VISIBLE) android.view.View.GONE else android.view.View.VISIBLE })
        keypadPanel = GridLayout(this).apply { columnCount = 3; visibility = android.view.View.GONE }
        "123456789*0#".forEach { digit ->
            val key = Button(this).apply { text = digit.toString(); textSize = 22f; isAllCaps = false }
            key.setOnTouchListener { _, event ->
                val call = CallSession.currentCall
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> { call?.playDtmfTone(digit); true }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { call?.stopDtmfTone(); true }
                    else -> true
                }
            }
            keypadPanel.addView(key, GridLayout.LayoutParams().apply {
                width = 0; height = dp(54); columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                setMargins(dp(3), dp(3), dp(3), dp(3))
            })
        }
        root.addView(keypadPanel)
        root.addView(control("Hold / resume"){val c=CallSession.currentCall;if(c?.state==Call.STATE_HOLDING)c.unhold() else c?.hold()})
        root.addView(control("End call"){CallSession.currentCall?.disconnect();finish()})
        setContentView(root);update()
    }
    private fun update(){
        val c=CallSession.currentCall
        if(c==null){title.text="Call ended";state.text="";handler.postDelayed({if(!isFinishing)finish()},900);return}
        title.text=c.details?.handle?.schemeSpecificPart?.ifBlank{"Call"}?:"Call"
        answerButton.isEnabled = c.state == Call.STATE_RINGING
        state.text=when(c.state){Call.STATE_RINGING->"Incoming call";Call.STATE_DIALING->"Calling…";Call.STATE_CONNECTING->"Connecting…";Call.STATE_ACTIVE->"Connected";Call.STATE_HOLDING->"On hold";Call.STATE_DISCONNECTED->"Call ended";else->"Call"}
    }
    override fun onResume(){super.onResume();handler.post(refresh)}
    override fun onPause(){handler.removeCallbacks(refresh);super.onPause()}
}
