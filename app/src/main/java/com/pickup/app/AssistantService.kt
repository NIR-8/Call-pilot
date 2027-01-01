package com.pickup.app

import android.app.Service
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.abs
import kotlin.math.sqrt
import android.os.*
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.app.NotificationCompat
import java.io.File
import java.util.Locale

/** Announces the caller. Call decisions are made with notification buttons; this service never opens the microphone. */
class AssistantService : Service() {
    private var tts: TextToSpeech? = null
    private var mp: MediaPlayer? = null
    private var backingMusic: MediaPlayer? = null
    private var speaking = false
    private var customRingtone = false
    private var ringtoneUri = ""
    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private val h = Handler(Looper.getMainLooper())
    private var number = ""
    private var who = ""
    private var known = true
    private var vip = false
    private var loud = false
    private var silenced = false
    private var keySession: android.media.session.MediaSession? = null
    private var keyReceiver: android.content.BroadcastReceiver? = null
    private var test = false
    private var preview = false
    private var eff = ""
    private var destroyed = false
    private var finished = false
    private var startAt = 0L
    private var sawRinging = false
    private var tcb: Any? = null
    private var sensorManager: SensorManager? = null
    private var motionSensor: Sensor? = null
    private var lastShakeAt = 0L
    private var lastBackTapAt = 0L
    private var lastBackTapPairAt = 0L
    private var lastX = 0f
    private var lastY = 0f
    private var lastZ = 0f
    private var gestureListener: SensorEventListener? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        // A service can receive another start while the previous announcement is still active.
        // Tear down its timer, TTS player and phone-state listener before creating the next run.
        h.removeCallbacksAndMessages(null)
        try { tts?.stop(); tts?.shutdown(); mp?.stop(); mp?.release(); backingMusic?.stop(); backingMusic?.release() } catch (_: Exception) { }
        tts = null
        mp = null
        backingMusic = null
        try {
            val previous = tcb
            val tm = getSystemService(TelephonyManager::class.java)
            if (previous != null && Build.VERSION.SDK_INT >= 31 && previous is TelephonyCallback)
                tm.unregisterTelephonyCallback(previous)
            else if (previous is PhoneStateListener) @Suppress("DEPRECATION") tm.listen(previous, PhoneStateListener.LISTEN_NONE)
        } catch (_: Exception) { }
        tcb = null
        finished = false
        destroyed = false
        speaking = false
        sawRinging = false
        test = i?.getBooleanExtra("test", false) ?: false
        preview = i?.getBooleanExtra("preview", false) ?: false
        customRingtone = i?.getBooleanExtra("custom_ringtone", false) ?: false
        ringtoneUri = i?.getStringExtra("ringtone_uri").orEmpty()
        val demo = test || preview
        number = i?.getStringExtra("number") ?: ""
        who = if (preview) "Dad" else if (test) "Test caller" else Notifier.name(this, number)
        known = demo || Notifier.lookup(this, number) != null
        vip = !demo && Store.isVip(this, number)
        loud = i?.getBooleanExtra("loud", false) ?: false
        Notifier.channel(this)
        val n = NotificationCompat.Builder(this, Notifier.CH)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("CallPilot is announcing")
            .setContentText("Use the call notification buttons to respond.")
            .setOngoing(true).build()
        try {
            if (Build.VERSION.SDK_INT >= 29)
                startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            else startForeground(7, n)
        } catch (e: Exception) {
            Store.log(this, "Announcement foreground start failed: ${e.javaClass.simpleName}")
            stopSelf(id)
            return START_NOT_STICKY
        }
        startAt = android.os.SystemClock.elapsedRealtime()
        stopVibration()
        if (customRingtone && !demo) startVibration()
        val callWatchStarted = if (!demo) watchCall() else false
        if (!demo) startAnswerGestures()
        if (customRingtone && !demo && !callWatchStarted) {
            Store.log(this, "Call-state watcher could not start; custom ringtone will stop at its safety timeout.")
        }
        // Start the selected ringtone immediately, before asynchronous TTS initialization.
        silenced = false
        if (!demo) watchKeys()
        if (customRingtone) startBackingMusic()
        // A loud VIP ring on silent/vibrate plays the tone only, with no spoken announcement.
        if (!loud) {
            lateinit var createdTts: TextToSpeech
            createdTts = TextToSpeech(this) { status ->
                if (tts === createdTts) onTtsInit(status, createdTts)
            }
            tts = createdTts
        }
        // A missing/failed phone-state callback must never leave a looping ringtone
        // running forever. Normal call-state events stop it sooner when available.
        h.postDelayed({
            if (!finished && !destroyed) {
                if (customRingtone) Store.log(this, "Custom ringtone safety timeout reached; stopping ringtone playback.")
                stopBackingMusic()
                stopSelfResult(id)
            }
        }, 90_000L)
        return START_NOT_STICKY
    }

    private fun onTtsInit(status: Int, source: TextToSpeech) {
        if (tts !== source || destroyed) return
        if (status != TextToSpeech.SUCCESS) {
            if (customRingtone) releaseAnnouncementAudioFocus() else stopSelf()
            return
        }
        val sp = Store.sp(this)
        source.setAudioAttributes(AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        val lang = sp.getString("lang", "") ?: ""
        eff = lang
        if (lang.isNotEmpty()) {
            val r = tts?.setLanguage(Locale.forLanguageTag(lang))
            if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts?.setLanguage(Locale.US); eff = ""
            }
        }
        val want = if (lang.isEmpty()) Locale.getDefault().language else Locale.forLanguageTag(lang).language
        val vn = sp.getString("voice", "") ?: ""
        if (vn.isNotEmpty()) {
            val v = try { tts?.voices?.firstOrNull { it.name == vn && it.locale.language == want } } catch (e: Exception) { null }
            if (v != null) tts?.voice = v
        }
        tts?.setSpeechRate(1.0f)
        tts?.setPitch(1.0f)
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(u: String?) {}
            override fun onError(u: String?) { h.post { if (tts === source) { duckRingtone(false); if (!customRingtone) stopSelf() } } }
            override fun onDone(u: String?) {
                h.post {
                    if (tts === source && u == "announcement") {
                        val keepForGestures = !test && !preview &&
                            (Store.flag(this@AssistantService, "gesture_shake_answer", false) ||
                             Store.flag(this@AssistantService, "gesture_backtap_answer", false))
                        if (!customRingtone) stopBackingMusic()
                        releaseAnnouncementAudioFocus()
                        duckRingtone(false)
                        if (!keepForGestures && !customRingtone) stopSelf()
                    }
                }
            }
        })
        val message = if (test)
            "CallPilot announcement test. You can answer, decline, or send a quick reply from the call controls."
        else Strings.incomingCall(sl(), vip, spoken())
        say(message)
    }

    private fun sl(): String {
        val sp = Store.sp(this)
        return if ((sp.getString("tts_provider", "builtin") ?: "builtin") == "builtin")
            eff else (sp.getString("lang", "") ?: "")
    }

    private fun spoken() = if (known) who else Strings.unknown(sl())

    /** Use the configured cloud voice when selected; fall back to Android text-to-speech. */
    private fun say(text: String) {
        val sp = Store.sp(this)
        val provider = sp.getString("tts_provider", "builtin") ?: "builtin"
        if (provider == "builtin" || Net.offline(this)) { speakTts(text); return }
        val lang = sp.getString("lang", "") ?: ""
        Thread {
            val f = try { Cloud.fetch(this, provider, text, lang) } catch (e: Exception) { null }
            h.post {
                if (destroyed) { f?.delete(); return@post }
                if (f == null) speakTts(text) else play(f, text)
            }
        }.start()
    }

    /**
     * 0 = voice overlays the ringtone/music (request ducking); 1 = request a short
     * exclusive focus window so music pauses while the announcement is spoken.
     * Android decides how other audio apps and the telephony ringtone respond.
     */
    private fun requestAnnouncementAudioFocus() {
        val manager = getSystemService(AudioManager::class.java) ?: return
        audioManager = manager
        val mode = Store.sp(this).getInt("announcement_mix_mode", 0)
        val gain = if (mode == 1) AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
                   else AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                val request = AudioFocusRequest.Builder(gain)
                    .setAudioAttributes(attrs)
                    .setAcceptsDelayedFocusGain(false)
                    .setWillPauseWhenDucked(mode == 1)
                    .setOnAudioFocusChangeListener { }
                    .build()
                audioFocusRequest = request
                manager.requestAudioFocus(request)
            } else {
                @Suppress("DEPRECATION")
                manager.requestAudioFocus(null, AudioManager.STREAM_MUSIC, gain)
            }
        } catch (e: Exception) { Store.log(this, "Announcement audio focus unavailable: ${e.javaClass.simpleName}") }
    }

    private fun releaseAnnouncementAudioFocus() {
        try {
            val manager = audioManager
            if (manager != null) {
                if (Build.VERSION.SDK_INT >= 26) audioFocusRequest?.let { manager.abandonAudioFocusRequest(it) }
                else {
                    @Suppress("DEPRECATION")
                    manager.abandonAudioFocus(null)
                }
            }
        } catch (_: Exception) { }
        audioFocusRequest = null
        audioManager = null
    }

    private fun play(f: File, text: String) {
        requestAnnouncementAudioFocus()
        try {
            mp?.release()
            val m = MediaPlayer()
            mp = m
            m.setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            m.setDataSource(f.absolutePath)
            m.setOnCompletionListener { f.delete(); duckRingtone(false); if (!customRingtone) stopBackingMusic(); releaseAnnouncementAudioFocus(); if (!customRingtone) stopSelf() }
            m.setOnErrorListener { _, _, _ -> f.delete(); if (!customRingtone) stopBackingMusic(); releaseAnnouncementAudioFocus(); speakTts(text); true }
            m.setOnPreparedListener { startBackingMusic(); duckRingtone(true); it.start() }
            m.prepareAsync()
        } catch (e: Exception) { f.delete(); if (!customRingtone) stopBackingMusic(); releaseAnnouncementAudioFocus(); speakTts(text) }
    }

    private fun speakTts(text: String) {
        if (silenced) return
        val t = tts ?: return
        requestAnnouncementAudioFocus()
        startBackingMusic()
        duckRingtone(true)
        val base = 100 + Store.sp(this).getInt("pause", 50) * 8
        val parts = text.split(Regex("(?<=[.!?।,;:])\\s+")).map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) { if (!customRingtone) stopSelf(); return }
        parts.forEachIndexed { i, p ->
            val last = i == parts.lastIndex
            t.speak(p, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD,
                null, if (last) "announcement" else "part$i")
            if (!last) {
                val strong = p.last() in ".!?।"
                t.playSilentUtterance(if (strong) base.toLong() else (base / 2).toLong(),
                    TextToSpeech.QUEUE_ADD, "pause$i")
            }
        }
    }


    /** Keep the ringtone low while the voice speaks so the words are not drowned. */
    private fun duckRingtone(on: Boolean) {
        speaking = on
        val level = if (on) 0.15f else 1.0f
        try { backingMusic?.setVolume(level, level) } catch (_: Exception) { }
    }

    /** Plays the CallPilot ringtone continuously until the call ends. */
    private fun startBackingMusic(fallback: android.net.Uri? = null) {
        if (silenced) return
        if (backingMusic != null) return
        val uri = fallback ?: ringtoneUri.takeIf { it.isNotBlank() }?.let { android.net.Uri.parse(it) }
            ?: AnnouncementMusic.choose(this)?.first ?: return
        try {
            val player = MediaPlayer()
            backingMusic = player
            player.setAudioAttributes(AudioAttributes.Builder()
                .setUsage(if (loud) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            player.setDataSource(this, uri)
            player.isLooping = true
            val level = if (speaking) 0.15f else 1.0f
            player.setVolume(level, level)
            player.setOnPreparedListener { if (!destroyed && !finished) it.start() else stopBackingMusic() }
            player.setOnErrorListener { _, _, _ -> ringtoneFailed(uri); true }
            player.prepareAsync()
        } catch (_: Exception) { ringtoneFailed(uri) }
    }

    /** An unreadable imported file must not leave the call silent: fall back to the chime. */
    private fun ringtoneFailed(uri: android.net.Uri) {
        stopBackingMusic()
        val chime = AnnouncementMusic.chime(this)?.first ?: return
        if (chime != uri) startBackingMusic(chime)
    }

    private fun stopBackingMusic() {
        val player = backingMusic
        backingMusic = null
        try { player?.setOnPreparedListener(null); player?.setOnErrorListener(null); player?.stop() } catch (_: Exception) { }
        try { player?.release() } catch (_: Exception) { }
    }

    private fun startVibration() {
        if (silenced) return
        if (!loud && getSystemService(AudioManager::class.java)?.ringerMode != AudioManager.RINGER_MODE_NORMAL) return
        try {
            @Suppress("DEPRECATION")
            getSystemService(Vibrator::class.java)?.vibrate(
                VibrationEffect.createWaveform(longArrayOf(0L, 800L, 1200L), 0),
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build())
        } catch (_: Exception) { }
    }

    private fun stopVibration() {
        try { getSystemService(Vibrator::class.java)?.cancel() } catch (_: Exception) { }
    }

    private fun watchCall(): Boolean {
        if (checkSelfPermission(android.Manifest.permission.READ_PHONE_STATE) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            Store.log(this, "Call watching unavailable: READ_PHONE_STATE permission is not granted.")
            return false
        }
        return try {
            val tm = getSystemService(TelephonyManager::class.java)
            if (Build.VERSION.SDK_INT >= 31) {
                val c = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                    override fun onCallStateChanged(state: Int) { h.post { callState(state) } }
                }
                tm.registerTelephonyCallback(mainExecutor, c); tcb = c
            } else {
                @Suppress("DEPRECATION")
                val l = object : PhoneStateListener() {
                    override fun onCallStateChanged(state: Int, number: String?) { h.post { callState(state) } }
                }
                @Suppress("DEPRECATION")
                tm.listen(l, PhoneStateListener.LISTEN_CALL_STATE); tcb = l
            }
            true
        } catch (e: Throwable) {
            Store.log(this, "Call watching unavailable: ${e.javaClass.simpleName}")
            false
        }
    }


    /**
     * Optional, local-only motion shortcuts. No microphone, network, or accessibility
     * service is used. Both shortcuts are opt-in and only act while this service is
     * tracking a real ringing call.
     */
    private fun startAnswerGestures() {
        val prefs = Store.sp(this)
        if (!prefs.getBoolean("gesture_shake_answer", false) &&
            !prefs.getBoolean("gesture_backtap_answer", false)) return
        val manager = getSystemService(SensorManager::class.java) ?: return
        val sensor = manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        sensorManager = manager
        motionSensor = sensor
        lastShakeAt = 0L
        lastBackTapAt = 0L
        lastBackTapPairAt = 0L
        val listener = object : SensorEventListener {
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
            override fun onSensorChanged(event: SensorEvent) {
                if (finished || destroyed || !sawRinging) return
                val x = event.values[0]
                val y = event.values[1]
                val z = event.values[2]
                val now = android.os.SystemClock.elapsedRealtime()
                val dx = abs(x - lastX)
                val dy = abs(y - lastY)
                val dz = abs(z - lastZ)
                lastX = x; lastY = y; lastZ = z

                if (prefs.getBoolean("gesture_shake_answer", false) &&
                    sqrt((dx * dx + dy * dy).toDouble()) > 24.0 &&
                    now - lastShakeAt > 450L) {
                    // Two separate hard shakes within 2 seconds; a single jolt only buzzes.
                    val second = lastShakeAt > 0L && now - lastShakeAt < 2000L
                    lastShakeAt = now
                    if (second) { rejectFromGesture("double shake"); return }
                    @Suppress("DEPRECATION")
                    getSystemService(android.os.Vibrator::class.java)?.vibrate(80L)
                }

                // A sharp pair of back-panel taps produces two brief Z-axis impulses.
                if (prefs.getBoolean("gesture_backtap_answer", false) && dz > 16f && dx < 6f && dy < 6f) {
                    if (lastBackTapAt > 0L && now - lastBackTapAt in 90L..480L &&
                        now - lastBackTapPairAt > 1400L) {
                        lastBackTapPairAt = now
                        lastBackTapAt = 0L
                        answerFromGesture("double-back-tap")
                    } else lastBackTapAt = now
                }
            }
        }
        gestureListener = listener
        manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_GAME)
    }

    private fun rejectFromGesture(source: String) {
        if (finished || destroyed || !sawRinging || number.isBlank()) return
        finished = true
        stopAnswerGestures()
        Store.log(this, "Incoming call rejected by $source gesture")
        Actions.run(this, "DECLINE", number)
        h.removeCallbacksAndMessages(null)
        try { tts?.stop(); mp?.stop() } catch (_: Exception) { }
        stopSelf()
    }

    private fun answerFromGesture(source: String) {
        if (finished || destroyed || !sawRinging || number.isBlank()) return
        finished = true
        stopAnswerGestures()
        Store.log(this, "Incoming call answered by $source gesture")
        Actions.run(this, "ANSWER", number)
        h.removeCallbacksAndMessages(null)
        try { tts?.stop(); mp?.stop() } catch (_: Exception) { }
        stopSelf()
    }

    private fun stopAnswerGestures() {
        try { gestureListener?.let { sensorManager?.unregisterListener(it) } } catch (_: Exception) { }
        gestureListener = null
        sensorManager = null
        motionSensor = null
    }

    private fun callState(state: Int) {
        if (finished || destroyed) return
        if (state == TelephonyManager.CALL_STATE_RINGING) { sawRinging = true; return }
        if (!sawRinging && android.os.SystemClock.elapsedRealtime() - startAt < 2500) return
        finished = true
        stopAnswerGestures()
        h.removeCallbacksAndMessages(null)
        try { tts?.stop(); mp?.stop(); stopBackingMusic() } catch (e: Exception) { }
        try { getSystemService(NotificationManager::class.java).cancel(Notifier.NID) } catch (e: Exception) { }
        stopSelf()
    }

    /** Volume or power button while ringing: stop the sound and vibration, keep the call ringing. */
    private fun silenceRing() {
        if (silenced || destroyed) return
        silenced = true
        try { tts?.stop(); mp?.release(); mp = null; stopBackingMusic() } catch (_: Exception) { }
        stopVibration()
        releaseAnnouncementAudioFocus()
        Store.log(this, "  -> ringing silenced by button")
    }

    private fun watchKeys() {
        stopWatchingKeys()
        val started = android.os.SystemClock.elapsedRealtime()
        try {
            val r = object : android.content.BroadcastReceiver() {
                override fun onReceive(c: android.content.Context, i: Intent) {
                    // Ignore volume changes Android makes itself as the call starts.
                    if (android.os.SystemClock.elapsedRealtime() - started < 800L) return
                    val now = i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1)
                    val before = i.getIntExtra("android.media.EXTRA_PREV_VOLUME_STREAM_VALUE", -1)
                    if (i.action == Intent.ACTION_SCREEN_OFF || now != before) silenceRing()
                }
            }
            val filter = android.content.IntentFilter("android.media.VOLUME_CHANGED_ACTION")
            filter.addAction(Intent.ACTION_SCREEN_OFF)
            androidx.core.content.ContextCompat.registerReceiver(this, r, filter,
                androidx.core.content.ContextCompat.RECEIVER_EXPORTED)
            keyReceiver = r
        } catch (_: Exception) { }
        // Also catches volume keys when the level is already at its limit.
        try {
            keySession = android.media.session.MediaSession(this, "CallPilotRing").apply {
                setPlaybackState(android.media.session.PlaybackState.Builder()
                    .setState(android.media.session.PlaybackState.STATE_PLAYING, 0L, 1f).build())
                setPlaybackToRemote(object : android.media.VolumeProvider(
                    android.media.VolumeProvider.VOLUME_CONTROL_RELATIVE, 100, 50) {
                    override fun onAdjustVolume(direction: Int) { if (direction != 0) h.post { silenceRing() } }
                })
                isActive = true
            }
        } catch (_: Exception) { }
    }

    private fun stopWatchingKeys() {
        try { keyReceiver?.let { unregisterReceiver(it) } } catch (_: Exception) { }
        keyReceiver = null
        try { keySession?.release() } catch (_: Exception) { }
        keySession = null
    }

    override fun onDestroy() {
        stopWatchingKeys()
        destroyed = true
        finished = true
        stopAnswerGestures()
        stopVibration()
        h.removeCallbacksAndMessages(null)
        try { tts?.stop(); tts?.shutdown(); mp?.release(); stopBackingMusic() } catch (e: Exception) { }
        releaseAnnouncementAudioFocus()
        try {
            val c = tcb
            val tm = getSystemService(TelephonyManager::class.java)
            if (c != null && Build.VERSION.SDK_INT >= 31 && c is TelephonyCallback)
                tm.unregisterTelephonyCallback(c)
            else if (c is PhoneStateListener) @Suppress("DEPRECATION") tm.listen(c, PhoneStateListener.LISTEN_NONE)
        } catch (e: Throwable) { }
        super.onDestroy()
    }
}
