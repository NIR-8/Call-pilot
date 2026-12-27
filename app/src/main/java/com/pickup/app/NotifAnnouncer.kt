package com.pickup.app

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.telephony.TelephonyManager
import androidx.core.app.NotificationManagerCompat
import java.util.Locale

/** Says "Notification from WhatsApp" (app name only, never the message) for the apps you picked. */
class NotifAnnouncer : NotificationListenerService(), TextToSpeech.OnInitListener {
    @Volatile private var tts: TextToSpeech? = null
    @Volatile private var ready = false
    private var eff = ""
    private var cfgSig = ""
    private val last = HashMap<String, Long>()
    @Volatile private var focusReq: AudioFocusRequest? = null
    private val active = HashMap<String, Long>()   // announcements queued or being spoken: id -> when queued
    private var seq = 0
    private val lock = Any()
    private var worker: HandlerThread? = null
    @Volatile private var wh: Handler? = null
    @Volatile private var lastReinit = 0L
    @Volatile private var retryPkg: String? = null
    @Volatile private var retryAt = 0L
    @Volatile private var lateLoggedAt = 0L

    companion object {
        fun hasAccess(c: Context): Boolean = NotificationManagerCompat.getEnabledListenerPackages(c).contains(c.packageName)
    }

    override fun onCreate() {
        super.onCreate()
        val ht = HandlerThread("pickup-announce")
        ht.start()
        worker = ht
        wh = Handler(ht.looper)
        lastReinit = SystemClock.elapsedRealtime()
        tts = TextToSpeech(this, this)
    }

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) return
        val t = tts ?: return
        t.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) { started(id) }
            override fun onDone(id: String?) { finish(id) }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) { finish(id) }
            override fun onStop(id: String?, interrupted: Boolean) { finish(id) }
        })
        ready = true
        // The slow language / voice setup happens once, here, off the main thread, instead of before every announcement.
        wh?.post {
            try {
                cfgSig = ""
                configureIfChanged(t)
                val p = retryPkg
                retryPkg = null
                if (p != null && SystemClock.elapsedRealtime() - retryAt < 8000L) announce(p)
            } catch (e: Exception) { }
        }
    }

    /** Re-applies language / voice / speed only when a setting actually changed (these calls can take seconds on some voices). */
    private fun configureIfChanged(t: TextToSpeech) {
        val sp = Store.sp(this)
        val lang = sp.getString("lang", "") ?: ""
        val vn = sp.getString("voice", "") ?: ""
        val sig = "$lang|$vn|100|100"
        if (sig == cfgSig) return
        cfgSig = sig
        eff = lang
        if (lang.isNotEmpty()) {
            val r = t.setLanguage(Locale.forLanguageTag(lang))
            if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) { t.setLanguage(Locale.US); eff = "" }
        }
        val want = if (lang.isEmpty()) Locale.getDefault().language else Locale.forLanguageTag(lang).language
        if (vn.isNotEmpty()) {
            val v = try { t.voices?.firstOrNull { it.name == vn && it.locale.language == want } } catch (e: Exception) { null }
            if (v != null) t.voice = v
        }
        t.setSpeechRate(1.0f)
        t.setPitch(1.0f)
    }

    /** Lowers whatever media is playing while the announcement is spoken. */
    private fun duck() {
        try {
            val am = getSystemService(AudioManager::class.java)
            val r = focusReq ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setOnAudioFocusChangeListener { }
                .build().also { focusReq = it }
            am.requestAudioFocus(r)
        } catch (e: Exception) { }
    }

    private fun abandon() {
        try { focusReq?.let { getSystemService(AudioManager::class.java).abandonAudioFocusRequest(it) } } catch (e: Exception) { }
    }

    /** An announcement ended (or was dropped). Gives the volume back once none are left. */
    private fun finish(id: String?) {
        if (id == null) return
        val empty = synchronized(lock) { if (active.remove(id) == null) return; active.isEmpty() }
        if (empty) abandon()
    }

    private fun started(id: String?) {
        if (id == null) return
        val queued = synchronized(lock) { active[id] } ?: return
        val ms = SystemClock.elapsedRealtime() - queued
        if (ms > 3000L) noteLate("Announcement started ${ms / 1000}s after it was queued (voice engine or audio output is slow)")
    }

    /** Writes a delay to the activity log, at most once per 10 minutes, so you can see where the time is lost. */
    private fun noteLate(msg: String) {
        val now = SystemClock.elapsedRealtime()
        if (lateLoggedAt != 0L && now - lateLoggedAt < 600_000L) return
        lateLoggedAt = now
        Store.log(this, msg)
    }

    /** The voice engine died or never started: bind to it again (at most every 30 seconds). */
    private fun reinit() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastReinit < 30_000L) return
        lastReinit = now
        ready = false
        Handler(Looper.getMainLooper()).post {
            try { tts?.shutdown() } catch (e: Exception) { }
            tts = TextToSpeech(this, this)
        }
    }

    private fun label(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) { pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() } }

    /** Runs on the worker thread. Queues the announcement; never lets old ones pile up or a stuck engine block new ones. */
    private fun announce(pkg: String) {
        val t = tts ?: return
        if (!ready) return
        configureIfChanged(t)
        val text = Strings.notif(eff, label(pkg))
        val now = SystemClock.elapsedRealtime()
        var restart = false
        val id: String? = synchronized(lock) {
            val oldest = active.values.minOrNull()
            if (oldest != null && now - oldest > 12_000L) { active.clear(); restart = true }   // engine stuck: start over
            if (active.size >= 3) null   // three already waiting: another would be stale by the time it is spoken
            else {
                val n = "n" + (++seq)
                active[n] = now
                n
            }
        }
        if (id == null) return
        if (restart) { try { t.stop() } catch (e: Exception) { } }
        duck()
        val r = t.speak(text, TextToSpeech.QUEUE_ADD, null, id)
        if (r != TextToSpeech.SUCCESS) {
            finish(id)
            retryPkg = pkg; retryAt = SystemClock.elapsedRealtime()
            reinit()
        }
    }

    @Suppress("DEPRECATION")
    private fun handle(s: StatusBarNotification) {
        if (!Store.flag(this, "announce", false)) return
        val pkg = s.packageName
        val n = s.notification
        if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0 || s.isOngoing) return
        if (!ready) { reinit(); return }
        val rank = Ranking()
        if (currentRanking.getRanking(s.key, rank) && rank.importance < NotificationManager.IMPORTANCE_DEFAULT) return
        if (Store.activeSchedule(this) == 1) return   // sleeping schedule
        if (currentInterruptionFilter > INTERRUPTION_FILTER_ALL) return   // Do Not Disturb
        if (getSystemService(AudioManager::class.java).ringerMode != AudioManager.RINGER_MODE_NORMAL) return
        val inCall = try { getSystemService(TelephonyManager::class.java).callState != TelephonyManager.CALL_STATE_IDLE } catch (e: Exception) { false }
        if (inCall) return
        val now = SystemClock.elapsedRealtime()
        if (now - (last[pkg] ?: 0L) < 6000L) return   // a burst of messages is announced once
        last[pkg] = now
        val lag = System.currentTimeMillis() - s.postTime
        if (lag > 4000L) noteLate("Android passed on a ${label(pkg)} notification ${lag / 1000}s after it was posted (phone battery limits can cause this)")
        announce(pkg)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val s = sbn ?: return
        // Only cheap checks here. Everything else runs on a worker thread so the main thread is never held up by the voice engine or audio system.
        if (!Store.flag(this, "announce", false)) return
        if (s.packageName == packageName || s.packageName !in Store.announceApps(this)) return
        wh?.post { try { handle(s) } catch (e: Exception) { } }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        try { NotificationListenerService.requestRebind(ComponentName(this, NotifAnnouncer::class.java)) } catch (e: Exception) { }
    }

    override fun onDestroy() {
        ready = false
        synchronized(lock) { active.clear() }
        abandon()
        try { tts?.shutdown() } catch (e: Exception) { }
        worker?.quitSafely()
        super.onDestroy()
    }
}
