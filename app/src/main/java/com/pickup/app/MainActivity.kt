package com.pickup.app

import android.Manifest
import android.app.Activity
import android.app.TimePickerDialog
import android.app.role.RoleManager
import android.content.Intent
import android.content.res.ColorStateList
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.content.SharedPreferences
import android.os.PowerManager
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var voiceBox: LinearLayout
    private lateinit var statusBox: LinearLayout
    private lateinit var readyPill: TextView
    private lateinit var vaultStatusLabel: TextView
    private lateinit var vaultStatusDot: TextView
    private lateinit var setupCard: View
    private var annRefresh: () -> Unit = {}
    private var handledRefresh: () -> Unit = {}
    private var dashRefresh: () -> Unit = {}
    private val prefL = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> try { dashRefresh() } catch (e: Throwable) { } }
    private val fields = mutableListOf<Pair<String, EditText>>()
    private var tts: TextToSpeech? = null
    private var dashboardBuilt = false
    private var pendingCall = ""
    private var shownOffline = false
    private var pendingPeopleIsVip = true

    private val cPrimary = Color.parseColor("#00796B")
    private val cPrimaryDark = Color.parseColor("#005B50")
    private val cTint = Color.parseColor("#E0F2EF")
    private val cBg = Color.parseColor("#F2F7F6")
    private val cCard = Color.WHITE
    private val cText = Color.parseColor("#1C1C1E")
    private val cMuted = Color.parseColor("#8E8E93")
    private val cLine = Color.parseColor("#E5E5EA")
    private val cOk = Color.parseColor("#34C759")
    private val cBad = Color.parseColor("#FF3B30")

    private fun dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()
    private fun shape(fill: Int, radius: Int, stroke: Int = 0, strokeColor: Int = cLine) = GradientDrawable().apply {
        setColor(fill); cornerRadius = dp(radius).toFloat()
        if (stroke > 0) setStroke(dp(stroke), strokeColor)
    }
    private fun lp(w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT,
                   l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0, wt: Float = 0f) =
        LinearLayout.LayoutParams(w, h, wt).apply { setMargins(dp(l), dp(t), dp(r), dp(b)) }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Heartbeat.schedule(applicationContext)
        try { if (!VaultUi.showWelcomeIfNeeded(this) { enterDashboard() }) enterDashboard() } catch (e: Throwable) { showCrash(e) }
    }

    private fun enterDashboard() {
        if (dashboardBuilt) return
        try {
            build(); dashboardBuilt = true
            updateVaultStatusBadge(); resumeDashboardWork(); requestDeviceControlPermissionsIfNeeded()
        } catch (e: Throwable) { showCrash(e) }
    }

    private fun requestDeviceControlPermissionsIfNeeded() {
        val camera = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val notifications = android.os.Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (camera && (fine || coarse) && notifications) return
        val prefs = Store.sp(this)
        if (prefs.getBoolean("device_control_permission_prompted_v2", false)) return
        android.app.AlertDialog.Builder(this)
            .setTitle("Enable phone controls")
            .setMessage("Camera is needed for the remote torch. Location is used only for Find my device. Notifications let the phone show prompts.")
            .setNegativeButton("Not now", null)
            .setPositiveButton("Grant permissions") { _, _ ->
                prefs.edit().putBoolean("device_control_permission_prompted_v2", true).apply()
                val requested = mutableListOf(Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                if (android.os.Build.VERSION.SDK_INT >= 33) requested.add(Manifest.permission.POST_NOTIFICATIONS)
                requestPermissions(requested.toTypedArray(), 80)
            }
            .setNeutralButton("App settings") { _, _ ->
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }.show()
    }

    private fun resumeDashboardWork() {
        try {
            if (shownOffline != Net.offline(this)) { recreate(); return }
            refreshStatus(); annRefresh(); handledRefresh(); dashRefresh()
            startDash(); Heartbeat.schedule(this); LiveService.sync(this)
            PickupWidget.refresh(this)
        } catch (e: Throwable) { }
    }

    private fun showCrash(e: Throwable) {
        val tvv = TextView(this).apply {
            text = "CallPilot could not draw its screen. Please send a screenshot of this:\n\n" + android.util.Log.getStackTraceString(e)
            textSize = 12f; setTextIsSelectable(true); setPadding(dp(16), dp(48), dp(16), dp(16))
        }
        setContentView(ScrollView(this).apply { addView(tvv) })
    }

    private fun build() {
        val sp = Store.sp(this)
        sp.edit().putString("tts_provider", "builtin").putInt("rate", 100).putInt("pitch", 100).remove("key")
            .putBoolean("s5_on", false).apply()
        window.statusBarColor = cBg
        window.navigationBarColor = cBg
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(32)) }
        voiceBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        fun tv(t: String, s: Float = 14f, color: Int = cText, bold: Boolean = false) = TextView(this).apply {
            text = t; textSize = s; setTextColor(color)
            typeface = Typeface.create("sans-serif" + if (bold) "-medium" else "", Typeface.NORMAL)
        }
        fun card(title: String, subtitle: String? = null): LinearLayout {
            val outer = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; background = shape(cCard, 18, 1)
                setPadding(dp(16), dp(2), dp(16), dp(2))
            }
            val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, dp(14)) }
            val arrow = tv("\u203A", 24f, cMuted)
            val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(52) }
            head.addView(tv(title, 16f, cText, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            head.addView(arrow)
            val key = "open_" + title
            fun show(open: Boolean) { body.visibility = if (open) View.VISIBLE else View.GONE; arrow.rotation = if (open) 90f else 0f }
            show(sp.getBoolean(key, false))
            head.setOnClickListener { val o = body.visibility != View.VISIBLE; show(o); sp.edit().putBoolean(key, o).apply() }
            outer.addView(head); outer.addView(body)
            if (subtitle != null) body.addView(tv(subtitle, 13f, cMuted), lp(b = 4))
            col.addView(outer, lp(t = 10))
            return body
        }
        fun btn(t: String, primary: Boolean = false, a: () -> Unit) = Button(this).apply {
            text = t; isAllCaps = false; textSize = 14f; stateListAnimator = null
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(if (primary) Color.WHITE else cPrimary)
            background = if (primary) shape(cPrimary, 12) else shape(cCard, 12, 1, cPrimary)
            minHeight = dp(46); minimumHeight = dp(46)
            setOnClickListener { a() }
        }
        fun tint(s: Switch) {
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            s.thumbTintList = ColorStateList(states, intArrayOf(cPrimary, Color.parseColor("#ECEFEF")))
            s.trackTintList = ColorStateList(states, intArrayOf(Color.parseColor("#80CBC4"), Color.parseColor("#B0BEC5")))
        }
        fun sw(t: String, k: String, def: Boolean, sub: String? = null, onChange: ((Boolean) -> Unit)? = null): View {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(52) }
            val tx = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            tx.addView(tv(t, 15f))
            if (sub != null) tx.addView(tv(sub, 12f, cMuted))
            val s = Switch(this).apply {
                isChecked = sp.getBoolean(k, def); tint(this)
                setOnCheckedChangeListener { _, v -> sp.edit().putBoolean(k, v).apply(); onChange?.invoke(v) }
            }
            row.addView(tx, lp(0, wt = 1f, r = 12)); row.addView(s)
            row.setOnClickListener { s.toggle() }
            return row
        }
        fun field(hintText: String, k: String): EditText {
            val e = EditText(this).apply {
                hint = hintText; setText(sp.getString(k, "")); textSize = 14f
                setTextColor(cText); setHintTextColor(Color.parseColor("#8A9695"))
                background = shape(Color.parseColor("#F8FAFA"), 10, 1)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                minLines = 2; gravity = Gravity.TOP
                addTextChangedListener(object : TextWatcher {
                    override fun afterTextChanged(s: Editable?) { sp.edit().putString(k, s.toString().trim()).apply() }
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                })
            }
            fields.add(k to e)
            return e
        }
        val is24 = android.text.format.DateFormat.is24HourFormat(this)
        fun fmt(m: Int): String = if (is24) String.format("%02d:%02d", m / 60, m % 60)
            else String.format("%d:%02d %s", if (m / 60 % 12 == 0) 12 else m / 60 % 12, m % 60, if (m / 60 < 12) "AM" else "PM")
        fun timePill(label: String, k: String, def: Int, onChange: () -> Unit): LinearLayout {
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                background = shape(cTint, 12); setPadding(dp(8), dp(8), dp(8), dp(8))
            }
            box.addView(tv(label, 11f, cMuted))
            val v = tv("", 20f, cPrimaryDark, true)
            fun upd() { v.text = fmt(sp.getInt(k, def)) }
            upd(); box.addView(v)
            box.setOnClickListener {
                val cur = sp.getInt(k, def)
                TimePickerDialog(this, { _, hh, mm -> sp.edit().putInt(k, hh * 60 + mm).apply(); upd(); onChange() }, cur / 60, cur % 60, is24).show()
            }
            return box
        }
        val shiftSw = HashMap<Int, Switch>()
        fun schedule(host: LinearLayout, i: Int, title: String) {
            val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            head.addView(tv(title, 15f, cPrimaryDark, true), lp(0, wt = 1f))
            val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val summary = tv("", 12f, cMuted)
            val dn = listOf("M", "T", "W", "T", "F", "S", "S")
            val dnFull = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
            fun refreshSummary() {
                val days = sp.getInt("s${i}_days", 127)
                val sel = (0..6).filter { (days shr it) and 1 == 1 }
                val dTxt = when { sel.size == 7 -> "Every day"; sel.isEmpty() -> "No days selected"
                    sel == listOf(0, 1, 2, 3, 4) -> "Mon-Fri"; sel == listOf(5, 6) -> "Weekends"
                    else -> sel.joinToString(", ") { dnFull[it] } }
                val s = sp.getInt("s${i}_start", Store.defStart[i]); val e = sp.getInt("s${i}_end", Store.defEnd[i])
                summary.text = "$dTxt  |  ${fmt(s)} to ${fmt(e)}" + if (s > e) " (next day)" else if (s == e) "  (empty window!)" else ""
                summary.setTextColor(if (days == 0 || s == e) cBad else cMuted)
            }
            fun applyActive(a: Boolean) { details.visibility = if (a) View.VISIBLE else View.GONE }
            val on = Switch(this).apply {
                isChecked = sp.getBoolean("s${i}_on", false); tint(this)
                setOnCheckedChangeListener { _, v ->
                    if (i in Store.SHIFTS) {
                        Store.setShift(this@MainActivity, i, v)
                        if (v) for (j in Store.SHIFTS) if (j != i) shiftSw[j]?.isChecked = false
                    } else sp.edit().putBoolean("s${i}_on", v).apply()
                    applyActive(v)
                }
            }
            head.addView(on)
            if (i in Store.SHIFTS) shiftSw[i] = on
            box.addView(head); box.addView(summary, lp(t = 2))
            val dayRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (d in 0..6) {
                val chip = TextView(this).apply {
                    text = dn[d]; gravity = Gravity.CENTER; textSize = 14f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); contentDescription = dnFull[d]
                }
                fun paint() {
                    val sel = ((sp.getInt("s${i}_days", 127) shr d) and 1) == 1
                    chip.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (sel) cPrimary else cTint) }
                    chip.setTextColor(if (sel) Color.WHITE else cMuted)
                }
                paint()
                chip.setOnClickListener { sp.edit().putInt("s${i}_days", sp.getInt("s${i}_days", 127) xor (1 shl d)).apply(); paint(); refreshSummary() }
                dayRow.addView(chip, LinearLayout.LayoutParams(0, dp(38), 1f).apply { setMargins(dp(2), 0, dp(2), 0) })
            }
            details.addView(dayRow, lp(t = 12))
            val times = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            times.addView(timePill("FROM", "s${i}_start", Store.defStart[i]) { refreshSummary() }, lp(0, wt = 1f, r = 6))
            times.addView(timePill("UNTIL", "s${i}_end", Store.defEnd[i]) { refreshSummary() }, lp(0, wt = 1f, l = 6))
            details.addView(times, lp(t = 12))
            box.addView(details)
            applyActive(on.isChecked); refreshSummary()
            host.addView(box)
            if (i < 4) host.addView(View(this).apply { setBackgroundColor(cLine) }, lp(h = 1, t = 14, b = 14))
        }
        fun spinner(items: List<String>, sel: Int, onPick: (Int) -> Unit): Spinner {
            val s = Spinner(this)
            s.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, items)
            s.background = shape(Color.parseColor("#F8FAFA"), 10, 1)
            s.setPadding(dp(8), dp(6), dp(8), dp(6)); s.setSelection(sel)
            s.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) { onPick(pos) }
                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
            return s
        }

        // ---------- header ----------
        val profileHeader = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(16), dp(18), dp(14)); background = shape(cCard, 20, 1, cLine)
        }
        profileHeader.addView(tv("Settings", 25f, cText, true))
        val vaultRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8)); background = shape(cPrimary, 18)
        }
        vaultStatusDot = tv("\u25CF", 12f, Color.parseColor("#B8E2C7"), true)
        vaultStatusLabel = tv("Vault not connected", 12f, Color.WHITE, true).apply { setPadding(dp(7), 0, 0, 0) }
        vaultRow.addView(vaultStatusDot); vaultRow.addView(vaultStatusLabel)
        profileHeader.addView(vaultRow, lp(w = ViewGroup.LayoutParams.WRAP_CONTENT, t = 12))
        readyPill = tv("", 12f, Color.WHITE, true).apply { setPadding(dp(10), dp(5), dp(10), dp(5)) }
        profileHeader.addView(readyPill, lp(w = ViewGroup.LayoutParams.WRAP_CONTENT, t = 9))
        profileHeader.addView(sw("CallPilot is ON", "enabled", true, "Turn off to let every call ring normally"), lp(t = 10))
        shownOffline = Net.offline(this)
        profileHeader.addView(sw("Offline mode", "offline", false, "Pauses website, updates and all internet use") {
            shownOffline = it; Net.changed(this)
        }, lp(t = 2))
        col.addView(profileHeader, lp(t = 8))

        // ---------- setup (hidden once ready) ----------
        val setup = card("Setup")
        setupCard = setup.parent as View
        statusBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        setup.addView(statusBox, lp(t = 6))
        val steps = listOf<Pair<String, () -> Unit>>(
            "1. Grant permissions" to {
                requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.SEND_SMS, Manifest.permission.RECEIVE_SMS,
                    Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.READ_PHONE_STATE,
                    Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.READ_CALL_LOG,
                    Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION), 1)
            },
            "2. Set as call screening app" to {
                startActivityForResult(getSystemService(RoleManager::class.java).createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING), 2)
            },
            "3. Battery: set to Unrestricted" to {
                try { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) }
                catch (e: Exception) { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            },
            "4. Allow display over other apps" to {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            },
            "5. App settings (allow auto-launch)" to {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            })
        steps.forEach { (t, a) -> setup.addView(btn(t, false, a), lp(t = 6)) }

        // ---------- people ----------
        val rules = card("People")
        rules.addView(btn("VIP callers") { managePeople(true) }, lp(t = 8))
        rules.addView(btn("Coworkers") { managePeople(false) }, lp(t = 6))
        rules.addView(btn("Greeting names") { GreetingNames.show(this) }, lp(t = 6))
        rules.addView(tv("Auto replies say a plain \"Hello,\" unless you give a contact a greeting name such as \"Shetty Sir\".", 12f, cMuted), lp(t = 8))

        // ---------- schedules ----------
        Store.normalizeShifts(this)
        val sch = card("Weekly schedules", "VIPs and repeat callers still ring through")
        schedule(sch, 1, "Sleeping")
        schedule(sch, 2, "Shift A")
        schedule(sch, 3, "Shift B")
        schedule(sch, 4, "Shift C (overnight)")
        sch.addView(View(this).apply { setBackgroundColor(cLine) }, lp(h = 1, t = 14, b = 10))
        sch.addView(tv("Shift message", 15f, cPrimaryDark, true))
        sch.addView(tv("One message for all shifts. {shift} becomes the name of the shift that is on.", 12f, cMuted), lp(t = 2, b = 6))
        fun syncShiftMessage() {
            val tpl = sp.getString("shift_msg_tpl", "") ?: ""
            val ed = sp.edit()
            for (i in 2..4) ed.putString("s${i}_msg", tpl.replace("{shift}", Store.scheduleName(this, i)))
            ed.apply()
        }
        val shiftMsg = field("I'm at work ({shift}). I'll call you back after my shift.", "shift_msg_tpl")
        shiftMsg.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) { syncShiftMessage() }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        sch.addView(shiftMsg)
        syncShiftMessage()

        // ---------- handled calls ----------
        val hc = card("Handled calls", "Cleared automatically after 6 days")
        val handledBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        hc.addView(btn("Clear handled history") {
            Store.clearHandled(this); handledRefresh(); dashRefresh()
            Toast.makeText(this, "Handled-call history cleared.", Toast.LENGTH_SHORT).show()
        }, lp(t = 8))
        hc.addView(handledBox, lp(t = 8))
        handledRefresh = {
            handledBox.removeAllViews()
            val items = Store.handled(this).take(25)
            if (items.isEmpty()) handledBox.addView(tv("Nothing yet.", 13f, cMuted))
            val f = java.text.SimpleDateFormat("MMM d, h:mm a", Locale.getDefault())
            for ((time, num, what) in items) {
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(6), 0, dp(6)) }
                val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                info.addView(tv(Notifier.name(this, num), 15f, cText, true))
                info.addView(tv(num + "  -  " + f.format(java.util.Date(time)) + "\n" + what, 12f, cMuted))
                row.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(Button(this).apply {
                    text = "Call"; isAllCaps = false; textSize = 13f; stateListAnimator = null
                    setTextColor(Color.WHITE); background = shape(cPrimary, 20)
                    minHeight = dp(40); minimumHeight = dp(40); minWidth = dp(72); minimumWidth = dp(72)
                    setOnClickListener { callNumber(num) }
                })
                handledBox.addView(row)
                handledBox.addView(View(this).apply { setBackgroundColor(cLine) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))
            }
        }

        // ---------- announcements ----------
        val ann = card("Announce notifications", "Says only \"Notification from WhatsApp\", never the message")
        ann.addView(sw("Announce notifications", "announce", false, "Skipped during calls, silent mode and the Sleeping schedule") { on ->
            if (on && !NotifAnnouncer.hasAccess(this)) startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        })
        val annInfo = tv("", 13f, cMuted)
        ann.addView(annInfo, lp(t = 4))
        annRefresh = {
            val ok = NotifAnnouncer.hasAccess(this)
            annInfo.text = (if (ok) "Notification access: allowed" else "Notification access: NOT allowed") + "\nApps selected: " + Store.announceApps(this).size
            annInfo.setTextColor(if (ok) cMuted else cBad)
        }
        ann.addView(btn("Choose apps") { pickApps { annRefresh() } }, lp(t = 8))

        // ---------- voice ----------
        val vc = card("Voice and ringtone")
        val langs = listOf("" to "Phone default", "en-IN" to "English (India)", "en-US" to "English (US)",
            "hi-IN" to "Hindi", "te-IN" to "Telugu", "kn-IN" to "Kannada", "ta-IN" to "Tamil")
        vc.addView(tv("Language", 13f, cMuted), lp(t = 10))
        vc.addView(spinner(langs.map { it.second }, langs.indexOfFirst { it.first == sp.getString("lang", "") }.coerceAtLeast(0)) {
            sp.edit().putString("lang", langs[it].first).apply(); refreshVoices()
        }, lp(t = 4))
        vc.addView(tv("Voice", 13f, cMuted), lp(t = 12))
        vc.addView(voiceBox, lp(t = 4))
        vc.addView(btn("Test voice") {
            val engine = tts
            if (engine == null) Toast.makeText(this, "Voice engine is still starting.", Toast.LENGTH_SHORT).show()
            else {
                val language = sp.getString("lang", "") ?: ""
                if (language.isNotEmpty()) {
                    val r = engine.setLanguage(Locale.forLanguageTag(language))
                    if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                        Toast.makeText(this, "That voice language is not installed. Using the phone default.", Toast.LENGTH_LONG).show()
                        engine.setLanguage(Locale.getDefault())
                    }
                }
                val selected = sp.getString("voice", "") ?: ""
                if (selected.isNotEmpty()) engine.voices?.firstOrNull { it.name == selected }?.let { engine.voice = it }
                engine.setSpeechRate(1.0f); engine.setPitch(1.0f)
                engine.speak("CallPilot voice test. This is how your incoming call announcements will sound.", TextToSpeech.QUEUE_FLUSH, null, "callpilot_voice_test")
            }
        }, lp(t = 8))
        val tracks = AnnouncementMusic.tracks(this)
        val choices = listOf("Chime") + tracks.map { it.second } + "Random"
        val current = when (sp.getInt("announcement_music_mode", 0)) {
            1 -> tracks.indexOfFirst { it.first.toString() == sp.getString("announcement_music_selected", "") } + 1
            2 -> choices.lastIndex
            else -> 0
        }
        vc.addView(tv("Ringtone", 13f, cMuted), lp(t = 14))
        vc.addView(spinner(choices, current) {
            val mode = if (it == 0) 0 else if (it == choices.lastIndex) 2 else 1
            sp.edit().putInt("announcement_music_mode", mode).apply()
            if (mode == 1) AnnouncementMusic.select(this, tracks[it - 1].first)
        }, lp(t = 4))

        // ---------- update ----------
        val upd = card("App update")
        upd.addView(tv("Installed: v" + Updater.installedName(this), 13f, cText), lp(t = 8))
        upd.addView(btn("Check for updates") { Updater.checkNow(this) }, lp(t = 8))

        val scroll = ScrollView(this).apply { setBackgroundColor(cBg); isFillViewport = true; clipToPadding = false; addView(col) }
        val shell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(cBg); setPadding(dp(10), 0, dp(10), 0) }
        shell.setOnApplyWindowInsetsListener { v, ins ->
            @Suppress("DEPRECATION")
            v.setPadding(dp(10), ins.systemWindowInsetTop, dp(10), ins.systemWindowInsetBottom)
            ins
        }
        shell.addView(scroll, LinearLayout.LayoutParams(-1, -1))
        setContentView(shell)
        try {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                val f = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                window.insetsController?.setSystemBarsAppearance(f, f)
            }
        } catch (e: Throwable) { }
        tts = TextToSpeech(this) { s -> if (s == TextToSpeech.SUCCESS) refreshVoices() }
    }

    private fun managePeople(isVip: Boolean, skip: Boolean = false) {
        PeoplePicker.show(this, isVip, skip) {
            pendingPeopleIsVip = isVip
            requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), 79)
        }
    }

    private fun updateVaultStatusBadge() {
        val state = CloudLog.vaultConnectionStatus(this)
        vaultStatusLabel.text = when (state) { "syncing" -> "Vault syncing..."; "synced" -> "Vault connected - synced"; "connected" -> "Vault connected"; "error" -> "Vault sync issue"; else -> "Vault not connected" }
        vaultStatusDot.setTextColor(when (state) { "syncing" -> Color.parseColor("#FFD166"); "synced", "connected" -> Color.parseColor("#B8E2C7"); "error" -> Color.parseColor("#FF8A80"); else -> Color.parseColor("#B0BEC5") })
    }

    override fun onResume() {
        super.onResume()
        if (!dashboardBuilt) return
        if (::vaultStatusLabel.isInitialized) updateVaultStatusBadge()
        resumeDashboardWork()
    }

    private fun startDash() { Store.sp(this).registerOnSharedPreferenceChangeListener(prefL) }
    private fun stopDash() { Store.sp(this).unregisterOnSharedPreferenceChangeListener(prefL) }

    override fun onPause() {
        stopDash(); PickupWidget.refresh(this)
        val ed = Store.sp(this).edit()
        for ((k, e) in fields) ed.putString(k, e.text.toString().trim())
        ed.apply()
        super.onPause()
    }

    override fun onDestroy() { tts?.shutdown(); super.onDestroy() }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 83 || requestCode == 84 || requestCode == 2) refreshStatus()
    }

    private fun callNumber(n: String) {
        if (n.none { it.isDigit() }) { Toast.makeText(this, "No number to call", Toast.LENGTH_SHORT).show(); return }
        val uri = Uri.parse("tel:" + Uri.encode(n))
        if (checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) startActivity(Intent(Intent.ACTION_CALL, uri))
        else { pendingCall = n; requestPermissions(arrayOf(Manifest.permission.CALL_PHONE), 77) }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 77 && pendingCall.isNotEmpty()) {
            val n = pendingCall; pendingCall = ""
            val uri = Uri.parse("tel:" + Uri.encode(n))
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) startActivity(Intent(Intent.ACTION_CALL, uri))
            else startActivity(Intent(Intent.ACTION_DIAL, uri))
        }
        if (requestCode == 1 || requestCode == 80 || requestCode == 83 || requestCode == 84) refreshStatus()
        if (requestCode == 79) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) managePeople(pendingPeopleIsVip)
            else {
                Toast.makeText(this, "Contacts permission is needed to browse your address book.", Toast.LENGTH_LONG).show()
                managePeople(pendingPeopleIsVip, true)
            }
        }
    }

    private fun pickApps(done: () -> Unit) {
        val pm = packageManager
        val sel = Store.announceApps(this).toMutableSet()
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
            .filter { it.first != packageName }.distinctBy { it.first }
            .sortedWith(compareBy({ it.first !in sel }, { it.second.lowercase() }))
        val checked = BooleanArray(apps.size) { apps[it].first in sel }
        android.app.AlertDialog.Builder(this).setTitle("Announce these apps")
            .setMultiChoiceItems(apps.map { it.second }.toTypedArray(), checked) { _, w, on -> if (on) sel.add(apps[w].first) else sel.remove(apps[w].first) }
            .setPositiveButton("Save") { _, _ -> Store.sp(this).edit().putStringSet("announce_apps", sel).apply(); done() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun refreshVoices() {
        val t = tts ?: return
        val sp = Store.sp(this)
        val lang = sp.getString("lang", "") ?: ""
        val want = if (lang.isEmpty()) Locale.getDefault().language else Locale.forLanguageTag(lang).language
        val list: List<Voice> = try {
            (t.voices ?: emptySet<Voice>()).filter { it.locale.language == want }
                .sortedWith(compareByDescending<Voice> { it.quality }.thenBy { it.name })
        } catch (e: Exception) { emptyList() }
        voiceBox.removeAllViews()
        if (list.isEmpty()) {
            voiceBox.addView(TextView(this).apply { text = "No voices installed for this language. Install one in Settings > Text-to-speech."; textSize = 13f; setTextColor(cMuted) })
            return
        }
        val names = listOf("Auto (best available)") + list.map { "${it.locale.displayName} - ${it.name}${if (it.isNetworkConnectionRequired) " (online)" else ""}" }
        val s = Spinner(this)
        s.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, names)
        s.background = shape(Color.parseColor("#F8FAFA"), 10, 1)
        s.setPadding(dp(8), dp(6), dp(8), dp(6))
        val cur = sp.getString("voice", "") ?: ""
        s.setSelection(list.indexOfFirst { it.name == cur } + 1)
        s.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                sp.edit().putString("voice", if (pos == 0) "" else list[pos - 1].name).apply()
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        voiceBox.addView(s)
    }

    private fun refreshStatus() {
        fun perm(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
        val items = listOf(
            perm(Manifest.permission.SEND_SMS) to "Send SMS",
            perm(Manifest.permission.RECEIVE_SMS) to "Receive SMS",
            perm(Manifest.permission.READ_CONTACTS) to "Contacts",
            perm(Manifest.permission.ANSWER_PHONE_CALLS) to "Answer calls",
            perm(Manifest.permission.READ_PHONE_STATE) to "Phone state",
            perm(Manifest.permission.READ_CALL_LOG) to "Call history",
            perm(Manifest.permission.POST_NOTIFICATIONS) to "Notifications",
            perm(Manifest.permission.CAMERA) to "Torch (Camera)",
            (perm(Manifest.permission.ACCESS_FINE_LOCATION) || perm(Manifest.permission.ACCESS_COARSE_LOCATION)) to "Find my device (Location)",
            getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_CALL_SCREENING) to "Call screening app",
            getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName) to "Battery unrestricted",
            Settings.canDrawOverlays(this) to "Display over other apps")
        statusBox.removeAllViews()
        for ((ok, label) in items) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            r.addView(TextView(this).apply {
                text = if (ok) "\u2713" else "\u2717"; setTextColor(Color.WHITE); textSize = 11f; gravity = Gravity.CENTER
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (ok) cOk else cBad) }
            }, LinearLayout.LayoutParams(dp(20), dp(20)).apply { setMargins(0, dp(4), dp(10), dp(4)) })
            r.addView(TextView(this).apply { text = label; textSize = 14f; setTextColor(if (ok) cText else cBad) })
            statusBox.addView(r)
        }
        val good = items.count { it.first }
        readyPill.visibility = if (good == items.size) View.GONE else View.VISIBLE
        readyPill.text = if (good == items.size) "\u2713 All set" else "$good of ${items.size} ready - finish Setup"
        readyPill.background = shape(if (good == items.size) Color.parseColor("#34C759") else Color.parseColor("#E65100"), 20)
        setupCard.visibility = if (good == items.size) View.GONE else View.VISIBLE
    }
}
