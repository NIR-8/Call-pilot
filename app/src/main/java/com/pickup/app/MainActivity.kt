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
import android.os.Handler
import android.os.Looper
import android.content.SharedPreferences
import android.os.PowerManager
import android.provider.ContactsContract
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
    private lateinit var logView: TextView
    private lateinit var statusBox: LinearLayout
    private lateinit var readyPill: TextView
    private lateinit var vaultStatusLabel: TextView
    private lateinit var vaultStatusDot: TextView
    private lateinit var setupCard: View
    private lateinit var busyRefresh: () -> Unit
    private var annRefresh: () -> Unit = {}
    private var handledRefresh: () -> Unit = {}
    private var dashRefresh: () -> Unit = {}
    private val ticker = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() { try { dashRefresh() } catch (e: Throwable) { }; ticker.postDelayed(this, 30_000) }
    }
    private val prefL = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> try { dashRefresh() } catch (e: Throwable) { } }
    private val fields = mutableListOf<Pair<String, EditText>>()
    private var tts: TextToSpeech? = null
    private var dashboardBuilt = false
    private val ringtonePickerRequest = 731

    // ---- palette ----
    private val cPrimary = Color.parseColor("#007AFF")
    private val cPrimaryDark = Color.parseColor("#0051A8")
    private val cTint = Color.parseColor("#EAF2FF")
    private val cBg = Color.parseColor("#F2F2F7")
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
        try {
            if (!showVaultWelcomeIfNeeded()) enterDashboard()
        } catch (e: Throwable) { showCrash(e) }
    }

    private fun enterDashboard() {
        if (dashboardBuilt) return
        try {
            build()
            dashboardBuilt = true
            updateVaultStatusBadge()
            resumeDashboardWork()
            requestDeviceControlPermissionsIfNeeded()
        } catch (e: Throwable) { showCrash(e) }
    }

    /** Ask once, in the foreground, for the two permissions required by remote torch and Find my device. */
    private fun requestDeviceControlPermissionsIfNeeded(force: Boolean = false) {
        val camera = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val notifications = android.os.Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (camera && (fine || coarse) && notifications) return
        val prefs = Store.sp(this)
        // The old flow marked the prompt as completed before the user chose anything.
        // A "Not now" tap or a denied dialog therefore permanently hid the only prompt.
        if (!force && prefs.getBoolean("device_control_permission_prompted_v2", false)) return
        android.app.AlertDialog.Builder(this)
            .setTitle("Enable phone controls")
            .setMessage("Camera permission is needed for the remote torch. Location is requested only when you use Find my device. To locate the phone while it is locked or CallPilot is closed, Android may also require Location set to Allow all the time in App settings; CallPilot does not continuously track you. Notifications let the phone show a tap-to-open Location settings prompt.")
            .setNegativeButton("Not now", null)
            .setPositiveButton("Grant permissions") { _, _ ->
                prefs.edit().putBoolean("device_control_permission_prompted_v2", true).apply()
                val requested = mutableListOf(
                    Manifest.permission.CAMERA,
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
                if (android.os.Build.VERSION.SDK_INT >= 33) requested.add(Manifest.permission.POST_NOTIFICATIONS)
                requestPermissions(requested.toTypedArray(), 80)
            }
            .setNeutralButton("App settings") { _, _ ->
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
            .show()
    }

    private fun resumeDashboardWork() {
        try {
            if (shownOffline != Net.offline(this)) { recreate(); return }
            refreshStatus(); busyRefresh(); annRefresh(); handledRefresh(); dashRefresh()
            startDash(); Heartbeat.schedule(this); LiveService.sync(this)
            PickupWidget.refresh(this); Updater.autoCheck(this)
        } catch (e: Throwable) { }
    }

    /**
     * The approved full-screen OneVault login is the launch page. The dashboard is
     * not built behind it; successful Vault sign-in explicitly enters the app.
     */
    private fun showVaultWelcomeIfNeeded(): Boolean {
        val prefs = Store.sp(this)
        val state = CloudLog.vaultConnectionStatus(this)
        if (state == "connected" || state == "synced") return false

        val dialog = android.app.Dialog(this)
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(26), dp(26), dp(26), dp(22))
            setBackgroundColor(cBg)
        }
        val scroll = ScrollView(this).apply { isFillViewport = true; addView(page) }
        val icon = ImageView(this).apply {
            setImageDrawable(packageManager.getApplicationIcon(packageName))
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        page.addView(icon, LinearLayout.LayoutParams(dp(78), dp(78)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(14) })
        page.addView(TextView(this).apply {
            text = "WELCOME TO CALLPILOT"
            textSize = 23f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            setTextColor(cText)
        })
        page.addView(TextView(this).apply {
            text = "Every Call. Smarter Handling."
            textSize = 14f; gravity = Gravity.CENTER; setTextColor(cMuted)
            setPadding(0, dp(7), 0, dp(18))
        })
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = shape(cCard, 18, 1, cLine)
        }
        card.addView(TextView(this).apply {
            text = "Connect with OneVault"
            textSize = 18f; typeface = Typeface.DEFAULT_BOLD; setTextColor(cText)
        })
        card.addView(TextView(this).apply {
            text = "Connect OneVault to finish setup and enable secure sync across your NIR8 apps."
            textSize = 13f; setTextColor(cMuted); setPadding(0, dp(7), 0, dp(14))
        })
        val user = EditText(this).apply {
            hint = "OneVault ID"; setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setPadding(dp(14), 0, dp(14), 0); background = shape(cBg, 12, 1, cLine)
        }
        val pass = EditText(this).apply {
            hint = "OneVault password"; setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setPadding(dp(14), 0, dp(14), 0); background = shape(cBg, 12, 1, cLine)
        }
        val phonePass = EditText(this).apply {
            hint = "Firebase phone@calls.nir8.in password"; setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setPadding(dp(14), 0, dp(14), 0); background = shape(cBg, 12, 1, cLine)
        }
        card.addView(user, LinearLayout.LayoutParams(-1, dp(52)).apply { bottomMargin = dp(10) })
        card.addView(pass, LinearLayout.LayoutParams(-1, dp(52)).apply { bottomMargin = dp(10) })
        card.addView(phonePass, LinearLayout.LayoutParams(-1, dp(52)))
        page.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })

        val signIn = Button(this).apply { text = "Sign in & sync securely"; isAllCaps = false; textSize = 15f }
        page.addView(signIn, LinearLayout.LayoutParams(-1, dp(54)).apply { bottomMargin = dp(9) })
        signIn.setOnClickListener {
            val id = user.text.toString().trim()
            val password = pass.text.toString()
            val phonePassword = phonePass.text.toString()
            if (id.isBlank() || password.isBlank() || phonePassword.isBlank()) {
                Toast.makeText(this, "Enter Vault credentials and the separate phone-service password.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            signIn.isEnabled = false; signIn.text = "Connecting…"
            CloudLog.setupVault(this, id, password, phonePassword) { ok, result ->
                runOnUiThread {
                    Toast.makeText(this, result, Toast.LENGTH_LONG).show()
                    if (ok) {
                        prefs.edit().putBoolean("vault_onboarding_skipped", false).putInt("vault_onboarding_version", 2).apply()
                        dialog.dismiss()
                        enterDashboard()
                    } else {
                        signIn.isEnabled = true; signIn.text = "Sign in & sync securely"
                    }
                }
            }
        }
        page.addView(Button(this).apply {
            text = "Create a new Vault ID"; isAllCaps = false
            setOnClickListener { dialog.dismiss(); showVaultRegistration() }
        }, LinearLayout.LayoutParams(-1, dp(50)).apply { bottomMargin = dp(8) })
        page.addView(TextView(this).apply {
            text = "One Vault. One Password. All Your Logins."
            textSize = 11f; gravity = Gravity.CENTER; setTextColor(cMuted)
            setPadding(dp(8), dp(8), dp(8), 0)
        })
        dialog.setContentView(scroll)
        dialog.setCancelable(false)
        dialog.setCanceledOnTouchOutside(false)
        dialog.show()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout(android.view.WindowManager.LayoutParams.MATCH_PARENT, android.view.WindowManager.LayoutParams.MATCH_PARENT)
        return true
    }

    private fun showVaultRegistration() {
        val dialog = android.app.Dialog(this)
        val shell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(cBg) }
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(8), dp(12), dp(8)); setBackgroundColor(cText) }
        header.addView(TextView(this).apply { text = "ONEVAULT REGISTRATION"; textSize = 14f; typeface = android.graphics.Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE) }, LinearLayout.LayoutParams(0, dp(48), 1f))
        header.addView(Button(this).apply { text = "Close"; isAllCaps = false; setOnClickListener { dialog.dismiss() } })
        val web = android.webkit.WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            webChromeClient = android.webkit.WebChromeClient()
            webViewClient = android.webkit.WebViewClient()
            loadUrl("https://nir-8.github.io/OneVault/?create=1")
        }
        shell.addView(header)
        shell.addView(web, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        dialog.setContentView(shell)
        dialog.setOnDismissListener {
            web.destroy()
            if (!dashboardBuilt) showVaultWelcomeIfNeeded()
        }
        dialog.show()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout(android.view.WindowManager.LayoutParams.MATCH_PARENT, android.view.WindowManager.LayoutParams.MATCH_PARENT)
    }

    /** Full-screen shared OneVault sign-in; retains CloudLog's existing session setup. */
    private fun showVaultWelcomeSignIn() {
        val dialog = android.app.Dialog(this)
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(24), dp(24), dp(24)); setBackgroundColor(cBg) }
        val heading = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        heading.addView(TextView(this).apply { text = "Connect OneVault"; textSize = 25f; typeface = Typeface.DEFAULT_BOLD; setTextColor(cText) }, LinearLayout.LayoutParams(0, -2, 1f))
        heading.addView(Button(this).apply { text = "Close"; isAllCaps = false; setOnClickListener { dialog.dismiss() } })
        page.addView(heading)
        page.addView(TextView(this).apply { text = "One Vault. One Password. All Your Logins."; textSize = 14f; setTextColor(cMuted); setPadding(0, dp(10), 0, dp(8)) })
        page.addView(TextView(this).apply { text = "Use the same Vault ID and password as your other NIR8 apps to connect supported app data."; textSize = 15f; setTextColor(cText); setPadding(0, 0, 0, dp(24)) })
        val user = EditText(this).apply { hint = "Vault user ID"; setSingleLine(true); inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS }
        val pass = EditText(this).apply { hint = "Vault password"; setSingleLine(true); inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD }
        val phonePass = EditText(this).apply { hint = "Firebase phone@calls.nir8.in password"; setSingleLine(true); inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD }
        page.addView(user, LinearLayout.LayoutParams(-1, dp(56)).apply { bottomMargin = dp(12) })
        page.addView(pass, LinearLayout.LayoutParams(-1, dp(56)).apply { bottomMargin = dp(12) })
        page.addView(phonePass, LinearLayout.LayoutParams(-1, dp(56)).apply { bottomMargin = dp(18) })
        val connect = Button(this).apply { text = "Connect & sync"; isAllCaps = false }
        page.addView(connect, LinearLayout.LayoutParams(-1, dp(54)).apply { bottomMargin = dp(10) })
        page.addView(Button(this).apply { text = "Create a new Vault ID"; isAllCaps = false; setOnClickListener { dialog.dismiss(); showVaultRegistration() } }, LinearLayout.LayoutParams(-1, dp(50)))
        connect.setOnClickListener {
            val id = user.text.toString().trim()
            val password = pass.text.toString()
            val phonePassword = phonePass.text.toString()
            if (id.isBlank() || password.isBlank() || phonePassword.isBlank()) { Toast.makeText(this, "Enter Vault credentials and the separate phone-service password.", Toast.LENGTH_SHORT).show(); return@setOnClickListener }
            connect.isEnabled = false; connect.text = "Connecting…"
            CloudLog.setupVault(this, id, password, phonePassword) { ok, result ->
                runOnUiThread {
                    connect.isEnabled = true
                    Toast.makeText(this, result, Toast.LENGTH_LONG).show()
                    if (ok) { dialog.dismiss(); updateVaultStatusBadge() }
                }
            }
        }
        dialog.setContentView(page); dialog.setCancelable(true); dialog.show()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout(android.view.WindowManager.LayoutParams.MATCH_PARENT, android.view.WindowManager.LayoutParams.MATCH_PARENT)
    }

    /** If building the screen ever fails, show the error instead of silently closing. */
    private fun showCrash(e: Throwable) {
        val tvv = TextView(this).apply {
            text = "CallPilot could not draw its screen. Please send a screenshot of this:\n\n" + android.util.Log.getStackTraceString(e)
            textSize = 12f; setTextIsSelectable(true); setPadding(dp(16), dp(48), dp(16), dp(16))
        }
        setContentView(ScrollView(this).apply { addView(tvv) })
    }

    private fun build() {
        val sp = Store.sp(this)
        sp.edit().putString("tts_provider", "builtin").remove("key").apply()
        window.statusBarColor = cBg
        window.navigationBarColor = cBg

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(32)) }
        voiceBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // ---------- small builders ----------
        var cardHost: LinearLayout = col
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
            val store = Store.sp(this)
            fun show(open: Boolean) { body.visibility = if (open) View.VISIBLE else View.GONE; arrow.rotation = if (open) 90f else 0f }
            show(store.getBoolean(key, title == "Right now"))
            head.setOnClickListener {
                val o = body.visibility != View.VISIBLE
                show(o); store.edit().putBoolean(key, o).apply()
            }
            outer.addView(head); outer.addView(body)
            if (subtitle != null) body.addView(tv(subtitle, 13f, cMuted), lp(b = 4))
            cardHost.addView(outer, lp(t = 10))
            return body
        }
        fun space(c: LinearLayout, h: Int = 10) = c.addView(View(this), lp(h = h))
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
        fun field(hintText: String, k: String, multiline: Boolean = true): EditText {
            val e = EditText(this).apply {
                hint = hintText; setText(sp.getString(k, "")); textSize = 14f
                setTextColor(cText); setHintTextColor(Color.parseColor("#8A9695"))
                background = shape(Color.parseColor("#F8FAFA"), 10, 1)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                if (multiline) { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES; minLines = 2; gravity = Gravity.TOP }
                else setSingleLine(true)
                addTextChangedListener(object : TextWatcher {
                    override fun afterTextChanged(s: Editable?) { sp.edit().putString(k, s.toString().trim()).apply() }
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                })
            }
            fields.add(k to e)
            return e
        }
        fun secret(hintText: String, k: String): EditText = field(hintText, k, false).also {
            it.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        fun saveAll() {
            val ed = sp.edit()
            for ((k, e) in fields) ed.putString(k, e.text.toString().trim())
            ed.apply()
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
        fun schedule(host: LinearLayout, i: Int, title: String, msgHint: String) {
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
            box.addView(head)
            box.addView(summary, lp(t = 2))

            val dayRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (d in 0..6) {
                val chip = TextView(this).apply {
                    text = dn[d]; gravity = Gravity.CENTER; textSize = 14f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    contentDescription = dnFull[d]
                }
                fun paint() {
                    val sel = ((sp.getInt("s${i}_days", 127) shr d) and 1) == 1
                    chip.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (sel) cPrimary else cTint) }
                    chip.setTextColor(if (sel) Color.WHITE else cMuted)
                }
                paint()
                chip.setOnClickListener {
                    sp.edit().putInt("s${i}_days", sp.getInt("s${i}_days", 127) xor (1 shl d)).apply(); paint(); refreshSummary()
                }
                dayRow.addView(chip, LinearLayout.LayoutParams(0, dp(38), 1f).apply { setMargins(dp(2), 0, dp(2), 0) })
            }
            details.addView(dayRow, lp(t = 12))
            val times = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            times.addView(timePill("FROM", "s${i}_start", Store.defStart[i]) { refreshSummary() }, lp(0, wt = 1f, r = 6))
            times.addView(timePill("UNTIL", "s${i}_end", Store.defEnd[i]) { refreshSummary() }, lp(0, wt = 1f, l = 6))
            details.addView(times, lp(t = 12))
            details.addView(sw("Text the caller", "s${i}_text", true, "Off = just decline silently"), lp(t = 4))
            details.addView(field(msgHint, "s${i}_msg"), lp(t = 2))
            box.addView(details)
            applyActive(on.isChecked); refreshSummary()
            host.addView(box)
            if (i < 5) host.addView(View(this).apply { setBackgroundColor(cLine) }, lp(h = 1, t = 14, b = 14))
        }
        fun slider(host: LinearLayout, label: String, k: String, min: Int, max: Int, def: Int, unit: String) {
            val t = tv("$label: ${sp.getInt(k, def)}$unit", 14f)
            val s = SeekBar(this)
            s.max = max - min; s.progress = sp.getInt(k, def) - min
            s.progressTintList = ColorStateList.valueOf(cPrimary); s.thumbTintList = ColorStateList.valueOf(cPrimary)
            s.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    t.text = "$label: ${p + min}$unit"
                    if (fromUser) sp.edit().putInt(k, p + min).apply()
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
            host.addView(t, lp(t = 8)); host.addView(s)
        }
        fun spinner(items: List<String>, sel: Int, onPick: (Int) -> Unit): Spinner {
            val s = Spinner(this)
            s.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, items)
            s.background = shape(Color.parseColor("#F8FAFA"), 10, 1)
            s.setPadding(dp(8), dp(6), dp(8), dp(6))
            s.setSelection(sel)
            s.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) { onPick(pos) }
                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
            return s
        }
        fun two(a: View, b: View, host: LinearLayout) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            r.addView(a, lp(0, wt = 1f, r = 5)); r.addView(b, lp(0, wt = 1f, l = 5))
            host.addView(r, lp(t = 8))
        }

        // ---------- header ----------
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = shape(cPrimary, 16)
            setPadding(dp(18), dp(14), dp(18), dp(12))
        }
        header.addView(tv("CallPilot", 24f, Color.WHITE, true))
        val vaultRow=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL;setPadding(dp(10),dp(6),dp(10),dp(6));background=shape(Color.parseColor("#176B61"),20) }
        vaultStatusDot=tv("●",12f,Color.parseColor("#B8E2C7"),true)
        vaultStatusLabel=tv("Vault not connected",12f,Color.WHITE,true).apply { setPadding(dp(7),0,0,0) }
        vaultRow.addView(vaultStatusDot);vaultRow.addView(vaultStatusLabel)
        header.addView(vaultRow,lp(w=ViewGroup.LayoutParams.WRAP_CONTENT,t=8))
        readyPill = tv("", 12f, Color.WHITE, true).apply { setPadding(dp(10), dp(4), dp(10), dp(4)) }
        header.addView(readyPill, lp(w = ViewGroup.LayoutParams.WRAP_CONTENT, t = 10))
        val master = sw("CallPilot is ON", "enabled", true, "Turn off to let every call ring normally")
        ((master as LinearLayout).getChildAt(0) as LinearLayout).let {
            (it.getChildAt(0) as TextView).setTextColor(Color.WHITE); (it.getChildAt(1) as TextView).setTextColor(Color.parseColor("#B2DFDB"))
        }
        header.addView(master, lp(t = 6))
        shownOffline = Net.offline(this)
        val offRow = sw("Offline mode", "offline", false, "Pauses website, updates and all internet use") { shownOffline = it; Net.changed(this) }
        ((offRow as LinearLayout).getChildAt(0) as LinearLayout).let {
            (it.getChildAt(0) as TextView).setTextColor(Color.WHITE); (it.getChildAt(1) as TextView).setTextColor(Color.parseColor("#B2DFDB"))
        }
        header.addView(offRow, lp(t = 0))
        col.addView(header, lp(t = 8))

        // ---------- primary Phone / Messages / Contacts navigation ----------
        // Keep the core communication surfaces visible immediately, without opening settings cards.
        val comms = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(2))
        }
        fun commsTile(iconRes: Int, label: String, action: () -> Unit) {
            val tile = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = shape(cCard, 22, 1, Color.parseColor("#E8EEEE"))
                setPadding(dp(8), dp(12), dp(8), dp(11))
                isClickable = true
                isFocusable = true
                contentDescription = label
                setOnClickListener { action() }
                elevation = dp(1).toFloat()
            }
            val icon = ImageView(this).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(cPrimary)
                background = shape(cTint, 22)
                setPadding(dp(13), dp(13), dp(13), dp(13))
                scaleType = ImageView.ScaleType.CENTER_INSIDE
            }
            tile.addView(icon, LinearLayout.LayoutParams(dp(52), dp(52)))
            tile.addView(tv(label, 12f, cText, true), lp(t = 8))
            comms.addView(tile, LinearLayout.LayoutParams(0, dp(94), 1f).apply {
                setMargins(dp(5), dp(2), dp(5), dp(2))
            })
        }
        commsTile(android.R.drawable.sym_action_call, "Phone") {
            startActivity(Intent(this, DialerActivity::class.java))
        }
        commsTile(android.R.drawable.ic_dialog_email, "Messages") {
            startActivity(Intent(this, SmsAppActivity::class.java))
        }
        commsTile(android.R.drawable.ic_menu_myplaces, "Contacts") {
            startActivity(Intent(this, ContactDirectoryActivity::class.java))
        }
        col.addView(comms, lp(t = 10, b = 4))

        // ---------- right now (dashboard) ----------
        val dash = card("Right now")
        val dashHead = tv("", 20f, cPrimaryDark, true)
        val dashSub = tv("", 13f, cMuted)
        val dashRows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        dash.addView(dashHead, lp(t = 8)); dash.addView(dashSub, lp(t = 2)); dash.addView(dashRows, lp(t = 6))
        val dGrey = Color.parseColor("#B0BEC5")
        val dAmber = Color.parseColor("#E65100")
        fun clock(ms: Long): String {
            val t = java.util.Calendar.getInstance().apply { timeInMillis = ms }
            val n = java.util.Calendar.getInstance()
            val hhmm = fmt(t.get(java.util.Calendar.HOUR_OF_DAY) * 60 + t.get(java.util.Calendar.MINUTE))
            fun same() = t.get(java.util.Calendar.YEAR) == n.get(java.util.Calendar.YEAR) && t.get(java.util.Calendar.DAY_OF_YEAR) == n.get(java.util.Calendar.DAY_OF_YEAR)
            if (same()) return hhmm
            n.add(java.util.Calendar.DAY_OF_YEAR, 1)
            return if (same()) "tomorrow $hhmm" else java.text.SimpleDateFormat("EEE", Locale.getDefault()).format(java.util.Date(ms)) + " $hhmm"
        }
        fun timeLeft(ms: Long): String {
            val m = ((ms - System.currentTimeMillis() + 59_999) / 60_000).toInt().coerceAtLeast(1)
            return if (m >= 60) "${m / 60}h ${m % 60}m left" else "$m min left"
        }
        fun dRow(state: Int, label: String, value: String) {   // state: 1 = on, 0 = off, 2 = needs attention
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            r.addView(View(this).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(when (state) { 1 -> cOk; 2 -> dAmber; else -> dGrey }) }
            }, LinearLayout.LayoutParams(dp(10), dp(10)).apply { setMargins(0, dp(6), dp(10), 0) })
            val tx = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            tx.addView(tv(label, 12f, cMuted)); tx.addView(tv(value, 14f, cText, state == 1))
            r.addView(tx, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            dashRows.addView(r, lp(t = 8))
        }
        dashRefresh = {
            val now = System.currentTimeMillis()
            val pOn = Store.flag(this, "enabled", true)
            val bu = Store.busyUntil(this)
            val busyOn = bu > now
            val curSch = Store.activeSchedule(this)
            val nxt = Store.nextSchedule(this)
            val netOff = Net.offline(this)
            val schEnd = if (curSch != null) Store.scheduleEnd(this, curSch) else 0L
            when {
                !pOn -> { dashHead.text = "CallPilot is OFF"; dashHead.setTextColor(cBad); dashSub.text = "Every call rings normally" }
                busyOn -> { dashHead.text = "Busy mode is ON"; dashHead.setTextColor(cPrimaryDark); dashSub.text = "Handling all calls until ${clock(bu)}  (${timeLeft(bu)})" }
                curSch != null -> { dashHead.text = Store.scheduleName(this, curSch) + " is ON"; dashHead.setTextColor(cPrimaryDark); dashSub.text = "Auto-handling calls until ${clock(schEnd)}  (${timeLeft(schEnd)})" }
                else -> { dashHead.text = "Listening for calls"; dashHead.setTextColor(cPrimaryDark); dashSub.text = "Asking you by voice on every call" }
            }
            dashRows.removeAllViews()
            val missed = if (busyOn) Store.busyCallers(this).size else 0
            dRow(if (busyOn) 1 else 0, "Busy mode",
                if (busyOn) "ON until ${clock(bu)}  (${timeLeft(bu)})" + (if (missed > 0) "\n$missed caller${if (missed == 1) "" else "s"} so far" else "") else "Off")
            if (curSch != null) dRow(1, "Schedule", "${Store.scheduleName(this, curSch)} until ${clock(schEnd)}  (${timeLeft(schEnd)})")
            else if (nxt != null) dRow(0, "Schedule", "None active now. Next: ${Store.scheduleName(this, nxt.first)}, ${clock(nxt.second)}")
            else dRow(0, "Schedule", "None switched on")
            dRow(if (netOff) 2 else 1, "Internet", if (netOff) "Offline mode ON: website, AI and cloud voices paused" else "Online")
            val midnight = java.util.Calendar.getInstance().apply {
                set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
            }.timeInMillis
            val hl = Store.handled(this)
            val todayN = hl.count { it.first >= midnight }
            val lastH = hl.firstOrNull()
            dRow(if (todayN > 0) 1 else 0, "Handled today",
                if (todayN == 0 || lastH == null) "No calls handled yet"
                else "$todayN call${if (todayN == 1) "" else "s"}\nLast: ${Notifier.name(this, lastH.second)} - ${lastH.third} (${clock(lastH.first)})")
        }

        // ---------- setup (hidden once everything is ready) ----------
        val setup = card("Setup")
        setupCard = setup.parent as View
        statusBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        setup.addView(statusBox, lp(t = 6))
        setup.addView(btn("Set CallPilot as default Phone app") {
            val roles = getSystemService(RoleManager::class.java)
            if (android.os.Build.VERSION.SDK_INT >= 29 && roles.isRoleAvailable(RoleManager.ROLE_DIALER)) {
                startActivityForResult(roles.createRequestRoleIntent(RoleManager.ROLE_DIALER), 83)
            } else Toast.makeText(this, "Android does not offer the default Phone role on this device.", Toast.LENGTH_LONG).show()
        }, lp(t = 8))
        setup.addView(tv("Keep your current Messages app as the default for now. CallPilot's MMS handling is not implemented yet, so taking the SMS role could lose picture messages.", 13f, cBad), lp(t = 8))
        setup.addView(btn("Review Android default apps") {
            startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
        }, lp(t = 8))
        space(setup, 6)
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
            "3. Battery: set CallPilot to Unrestricted" to {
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
        setup.addView(btn("Grant torch & location permissions") { requestDeviceControlPermissionsIfNeeded(true) }, lp(t = 8))
        setup.addView(btn("Open CallPilot app permissions") {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }, lp(t = 6))
        setup.addView(btn("Allow location when phone is locked (optional)") {
            Toast.makeText(this, "In App permissions → Location, choose Allow all the time if Android offers it. Find my device still requests a one-time fix only.", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }, lp(t = 6))
        setup.addView(tv("Torch needs Camera permission. Find my device needs Location permission. Remote location while the app is closed may additionally need Allow all the time. CallPilot requests location only when you use Find my device; it does not continuously track. If Android has permanently denied a permission, open App permissions above and enable it manually. If Send SMS stays red: open App settings, tap the three dots, choose Allow restricted settings, then grant again.", 12f, cMuted), lp(t = 10))

        // ---------- first-party phone and SMS surfaces ----------
        val phone = card("Phone", "Dial numbers, browse recent calls and open contacts")
        phone.addView(btn("Open dial pad") { startActivity(Intent(this, DialerActivity::class.java)) }, lp(t = 8))
        val messages = card("Messages", "Your SMS inbox and conversations")
        messages.addView(btn("Open inbox") { startActivity(Intent(this, SmsAppActivity::class.java)) }, lp(t = 8))

        // ---------- central configuration menu ----------
        val configure = card("Configure", "All call behaviour, gestures, announcements and voice preferences")
        configure.addView(tv("Choose how CallPilot responds to calls and how spoken announcements sound. Options that Android restricts will explain their limits.", 13f, cMuted), lp(t = 6))
        cardHost = configure

        // ---------- call rules ----------
        val rules = card("Call rules")
        rules.addView(tv("VIPs and coworkers", 14f, cPrimaryDark, true), lp(t = 8))
        rules.addView(tv("Manage these lists directly in CallPilot. Choose people from your contacts; no special Contacts groups or labels are required.", 12f, cMuted), lp(t = 4))
        rules.addView(btn("Manage VIP callers") { managePeople(true) }, lp(t = 8))
        rules.addView(btn("Manage coworkers") { managePeople(false) }, lp(t = 6))
        space(rules, 6)
        rules.addView(sw("VIP calls ring normally", "vipring", true, "Skips the voice assistant"))
        rules.addView(sw("Text VIPs when I'm at work", "viptext", true, "VIPs still ring through, and also get your shift message (once per 3 hours). Not sent in busy mode"))
        rules.addView(sw("Repeat callers ring through", "repeat", true, "Same person calls twice within 3 minutes"))
        rules.addView(sw("Auto-decline unknown callers", "blockunknown", false, "Numbers not in your contacts"))
        rules.addView(sw("Never text unknown numbers", "notextunknown", false, "Only reply to saved contacts"))
        rules.addView(tv("SMS reply SIM", 13f, cMuted), lp(t = 8))
        val simOpts = listOf("Phone default SIM", "Same SIM that got the call", "Always SIM 1", "Always SIM 2")
        rules.addView(spinner(simOpts, sp.getInt("sms_sim", if (sp.getBoolean("simreply2", false)) 1 else 0)) {
            sp.edit().putInt("sms_sim", it).apply()
        }, lp(t = 4))

        // ---------- missed-call and special situation replies ----------
        val missed = card("Missed-call replies", "Automatic SMS after a call is confirmed as unanswered")
        missed.addView(sw("Reply to unanswered calls", "reply_missed", true,
            "Checks the phone call history after the call ends; answered calls are not texted"))
        missed.addView(field("Sorry, I missed your call. I'll get back to you as soon as I can.", "missed_msg"), lp(t = 2))
        missed.addView(View(this).apply { setBackgroundColor(cLine) }, lp(h = 1, t = 12, b = 8))
        missed.addView(sw("Reply when phone is silent or vibrating", "reply_silent", true,
            "Uses a separate message when the call is missed in silent or vibrate mode"))
        missed.addView(field("Sorry, I couldn't answer because my phone was on silent or vibrate. I'll call you back.", "silent_msg"), lp(t = 2))
        missed.addView(View(this).apply { setBackgroundColor(cLine) }, lp(h = 1, t = 12, b = 8))
        missed.addView(sw("Reply when I'm already on another call", "reply_busyline", true,
            "Sends a courtesy SMS but leaves call-waiting behavior unchanged"))
        missed.addView(field("I'm already on another call. I'll call you back as soon as I'm free.", "busyline_msg"), lp(t = 2))
        missed.addView(tv("Requires the Call history permission in Setup. If Android or the phone manufacturer blocks call-log access, CallPilot will record that it could not verify the missed call and will not send a duplicate or uncertain SMS.", 12f, cMuted), lp(t = 8))

        // ---------- busy ----------
        val busy = card("Busy mode", "Handle every call for a while")
        val busyInfo = tv("", 14f, cMuted)
        busy.addView(busyInfo, lp(t = 8))
        val busyRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val busyBtns = mutableListOf<Pair<Button, Int>>()
        fun busyActive() = sp.getLong("busy_until", 0L) > System.currentTimeMillis()
        busyRefresh = {
            val u = sp.getLong("busy_until", 0L)
            val chosen = if (busyActive()) sp.getInt("busy_h", 0) else 0
            busyInfo.text = if (busyActive()) "Busy until " + java.text.SimpleDateFormat("h:mm a", Locale.getDefault()).format(java.util.Date(u)) else "Busy mode is off"
            busyInfo.setTextColor(if (busyActive()) cPrimaryDark else cMuted)
            busyBtns.forEach { (bt, h) ->
                val sel = h == chosen
                bt.background = if (sel) shape(cPrimary, 12) else shape(cCard, 12, 1, cPrimary)
                bt.setTextColor(if (sel) Color.WHITE else cPrimary)
            }
        }
        for (h in listOf(1, 2, 4, 0)) {
            val bt = btn(if (h == 0) "Off" else "${h}h") {
                sp.edit().putLong("busy_until", if (h == 0) 0L else System.currentTimeMillis() + h * 3_600_000L).putInt("busy_h", h).putInt("busy_voice_mins", 0).remove("busy_custom").apply(); if (h == 0) Notifier.summary(this); busyRefresh(); PickupWidget.refresh(this)
            }
            busyBtns.add(bt to h)
            busyRow.addView(bt, lp(0, wt = 1f, l = 3, r = 3))
        }
        busy.addView(busyRow, lp(t = 8))

        // ---------- handled calls ----------
        val hc = card("Handled calls", "Automatically cleared after 6 days; use Clear to remove them sooner")
        hc.addView(sw("No busy tone", "ringout", true, "Busy mode, shifts and the not-in-contacts rule let the caller hear normal ringing (or your carrier voicemail) instead of a busy tone"))
        val handledBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        hc.addView(btn("Clear handled history") {
            Store.clearHandled(this)
            handledRefresh()
            dashRefresh()
            Toast.makeText(this, "Handled-call history cleared.", Toast.LENGTH_SHORT).show()
        }, lp(t = 8))
        hc.addView(handledBox, lp(t = 8))
        handledRefresh = {
            handledBox.removeAllViews()
            val items = Store.handled(this).take(25)
            if (items.isEmpty()) handledBox.addView(tv("Nothing yet.", 13f, cMuted))
            val fmt = java.text.SimpleDateFormat("MMM d, h:mm a", Locale.getDefault())
            for ((time, num, what) in items) {
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(6), 0, dp(6)) }
                val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                info.addView(tv(Notifier.name(this, num), 15f, cText, true))
                info.addView(tv(num + "  -  " + fmt.format(java.util.Date(time)) + "\n" + what, 12f, cMuted))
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
        // ---------- announce notifications ----------
        val ann = card("Announce notifications", "Says only \"Notification from WhatsApp\" - never the message")
        ann.addView(sw("Announce notifications", "announce", false, "Skipped during calls, silent mode, Do Not Disturb and the Sleeping schedule") { on ->
            if (on && !NotifAnnouncer.hasAccess(this)) startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        })
        val annInfo = tv("", 13f, cMuted)
        ann.addView(annInfo, lp(t = 4))
        annRefresh = {
            val ok = NotifAnnouncer.hasAccess(this)
            annInfo.text = (if (ok) "Notification access: allowed" else "Notification access: NOT allowed - tap the button below") + "\nApps selected: " + Store.announceApps(this).size
            annInfo.setTextColor(if (ok) cMuted else cBad)
        }
        ann.addView(btn("Choose apps") { pickApps { annRefresh() } }, lp(t = 8))
        ann.addView(btn("Allow notification access") { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }, lp(t = 8))

        // Keep account connection separate from call configuration.
        cardHost = col

        // ---------- shared OneVault account ----------
        val cl = card("OneVault connection", "CallPilot uses the same Vault account as OneVault for encrypted call logs and remote controls")
        cl.addView(sw("Send call log to OneVault", "cloud_log", false, "Only call events; encrypted before upload"))
        cl.addView(sw("Sync SMS to OneVault", "cloud_sms", false, "Separate consent; disabled by default. OTP and verification messages are excluded."))
        cl.addView(sw("Sync contacts to OneVault", "cloud_contacts", false, "Separate consent; uploads an encrypted address-book snapshot once per day."))
        cl.addView(sw("Instant commands", "live_cmds", false, "Keeps remote call controls responsive") { LiveService.sync(this) })
        cl.addView(sw("Allow website to send SMS", "remote_sms_enabled", false, "Off by default. Only numbers listed below can receive remote SMS; maximum 10 per day."))
        val remoteSmsAllowlist = EditText(this).apply {
            hint = "Allowed numbers (comma separated)"
            textSize = 14f; setSingleLine(false); minLines = 2; maxLines = 3
            setTextColor(cText); setHintTextColor(Color.parseColor("#8A9695"))
            background = shape(Color.parseColor("#F8FAFA"), 10, 1)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setText(sp.getString("remote_sms_allowlist", ""))
        }
        cl.addView(remoteSmsAllowlist, lp(t = 8))
        cl.addView(btn("Save allowed numbers") {
            val cleaned = remoteSmsAllowlist.text.toString().split(",", ";", "\\n")
                .map { it.filter { ch -> ch.isDigit() } }.filter { it.length >= 5 }.distinct()
            sp.edit().putString("remote_sms_allowlist", cleaned.joinToString(",")).apply()
            remoteSmsAllowlist.setText(cleaned.joinToString(", "))
            Toast.makeText(this, cleaned.size.toString() + " allowed number(s) saved", Toast.LENGTH_SHORT).show()
        }, lp(t = 6))
        val vaultId = EditText(this).apply {
            hint = "Vault user ID"; textSize = 14f; setSingleLine(true)
            setTextColor(cText); setHintTextColor(Color.parseColor("#8A9695"))
            background = shape(Color.parseColor("#F8FAFA"), 10, 1)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setText(Store.sp(this@MainActivity).getString("cl_vault_user", "232615"))
        }
        val vaultPassword = EditText(this).apply {
            hint = "Vault password"; textSize = 14f; setSingleLine(true)
            setTextColor(cText); setHintTextColor(Color.parseColor("#8A9695"))
            background = shape(Color.parseColor("#F8FAFA"), 10, 1)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val phoneAccountPassword = EditText(this).apply {
            hint = "Phone service account password"; textSize = 14f; setSingleLine(true)
            setTextColor(cText); setHintTextColor(Color.parseColor("#8A9695"))
            background = shape(Color.parseColor("#F8FAFA"), 10, 1)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        cl.addView(vaultId, lp(t = 8))
        cl.addView(vaultPassword, lp(t = 8))
        cl.addView(tv("Create or reset phone@calls.nir8.in in Firebase Authentication. Enter that account's password below; the Vault admin password is used only for setup/migration.", 12f, cMuted), lp(t = 8))
        cl.addView(phoneAccountPassword, lp(t = 6))
        val clInfo = tv("", 12f, cMuted)
        cl.addView(clInfo, lp(t = 6))
        cl.addView(btn("Connect OneVault") {
            val id = vaultId.text.toString().trim()
            val pass = vaultPassword.text.toString()
            val phonePass = phoneAccountPassword.text.toString()
            if (id.isBlank() || pass.isBlank() || phonePass.isBlank()) { clInfo.text = "Enter your Vault credentials and the separate phone-account password."; return@btn }
            clInfo.text = "Connecting securely…"
            CloudLog.setupVault(this, id, pass, phonePass) { ok, msg ->
                runOnUiThread { clInfo.text = msg; if (ok) { vaultPassword.setText(""); phoneAccountPassword.setText("") }; updateVaultStatusBadge() }
            }
        }, lp(t = 8))
        cl.addView(btn("Create Vault ID") {
            showVaultRegistration()
        }, lp(t = 8))
        // Weekly call schedules are part of Configure as well.
        cardHost = configure
        // ---------- schedules ----------
        Store.normalizeShifts(this)
        val sch = card("Weekly schedules", "VIPs and repeat callers still ring through")
        space(sch, 8)
        schedule(sch, 1, "Sleeping", "Message (empty = default sleeping text)")
        schedule(sch, 2, "Shift A", "Message (empty = default working text)")
        schedule(sch, 3, "Shift B", "Message (empty = default working text)")
        schedule(sch, 4, "Shift C (overnight)", "Message (empty = default working text)")
        schedule(sch, 5, "Custom", "Message (empty = default working text)")

        // Voice and gesture preferences live in the central Configure menu.
        cardHost = configure
        // ---------- language & voice ----------
        val vc = card("Announcements, sound and gestures")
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
            if (engine == null) {
                Toast.makeText(this, "Voice engine is still starting. Try again in a moment.", Toast.LENGTH_SHORT).show()
            } else {
                val language = sp.getString("lang", "") ?: ""
                if (language.isNotEmpty()) {
                    val result = engine.setLanguage(Locale.forLanguageTag(language))
                    if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                        Toast.makeText(this, "That voice language is not installed. Using the phone default.", Toast.LENGTH_LONG).show()
                        engine.setLanguage(Locale.getDefault())
                    }
                }
                val selected = sp.getString("voice", "") ?: ""
                if (selected.isNotEmpty()) engine.voices?.firstOrNull { it.name == selected }?.let { engine.voice = it }
                engine.setSpeechRate(sp.getInt("rate", 100) / 100f)
                engine.setPitch(sp.getInt("pitch", 100) / 100f)
                engine.speak("CallPilot voice test. This is how your incoming call announcements will sound.",
                    TextToSpeech.QUEUE_FLUSH, null, "callpilot_voice_test")
            }
        }, lp(t = 8))
        vc.addView(tv("Announcement ringtone library", 13f, cMuted), lp(t = 14))
        vc.addView(tv("Add your own music or ringtone clips. They play quietly underneath the spoken caller announcement.", 12f, cMuted), lp(t = 4))
        vc.addView(btn("＋ Add ringtone / music") {
            val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type = "audio/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            }
            try { startActivityForResult(pick, ringtonePickerRequest) } catch (e: Exception) { Toast.makeText(this, "No audio picker is available.", Toast.LENGTH_LONG).show() }
        }, lp(t = 6))
        val ringtoneStatus = tv("", 12f, cMuted)
        fun refreshRingtoneStatus() {
            val tracks = AnnouncementMusic.tracks(this)
            ringtoneStatus.text = if (tracks.isEmpty()) "No custom audio added yet." else tracks.joinToString("\\n") { "• " + it.second } + "\\n" + tracks.size + " audio file(s) available"
        }
        vc.addView(ringtoneStatus, lp(t = 5))
        vc.addView(btn("Clear ringtone library") {
            android.app.AlertDialog.Builder(this).setMessage("Remove all imported announcement audio from CallPilot?").setNegativeButton("Cancel", null).setPositiveButton("Remove") { _, _ -> AnnouncementMusic.clear(this); refreshRingtoneStatus() }.show()
        }, lp(t = 4))
        refreshRingtoneStatus()
        vc.addView(tv("Playback", 13f, cMuted), lp(t = 12))
        val playbackModes = listOf("Off — voice only", "Selected ringtone", "Random ringtone each call")
        vc.addView(spinner(playbackModes, sp.getInt("announcement_music_mode", 0).coerceIn(0, 2)) { sp.edit().putInt("announcement_music_mode", it).apply() }, lp(t = 4))
        val availableTracks = AnnouncementMusic.tracks(this)
        vc.addView(tv("Selected audio", 12f, cMuted), lp(t = 8))
        vc.addView(spinner(if (availableTracks.isEmpty()) listOf("No audio imported") else availableTracks.map { it.second },
            availableTracks.indexOfFirst { it.first.toString() == sp.getString("announcement_music_selected", "") }.coerceAtLeast(0)) {
            if (availableTracks.isNotEmpty()) AnnouncementMusic.select(this, availableTracks[it].first)
        }, lp(t = 4))
        vc.addView(tv("Choose Selected ringtone or Random ringtone each call to play imported audio alongside the spoken announcement.", 12f, cMuted), lp(t = 5))
        vc.addView(btn("Preview selected / random audio") {
            val track = AnnouncementMusic.choose(this)
            if (track == null) Toast.makeText(this, "Add audio and enable playback first.", Toast.LENGTH_LONG).show() else try {
                val p = android.media.MediaPlayer(); p.setDataSource(this, track.first); p.setVolume(0.35f, 0.35f); p.setOnCompletionListener { it.release() }; p.setOnErrorListener { mp, _, _ -> mp.release(); true }; p.prepare(); p.start()
            } catch (e: Exception) { Toast.makeText(this, "Could not preview this audio.", Toast.LENGTH_SHORT).show() }
        }, lp(t = 6))
        vc.addView(tv("Music and announcement sync", 13f, cMuted), lp(t = 14))
        val mixModes = listOf(
            "Voice over music — keep ringtone/music playing quietly",
            "Music break — pause other music while the voice speaks"
        )
        vc.addView(spinner(mixModes, sp.getInt("announcement_mix_mode", 0).coerceIn(0, 1)) {
            sp.edit().putInt("announcement_mix_mode", it).apply()
        }, lp(t = 4))
        vc.addView(tv("The first mode asks Android to lower other audio under the announcement. The second asks Android to pause other music briefly, then resume it. Ringtone handling varies by phone, so use the demo and a real incoming-call test to compare.", 12f, cMuted), lp(t = 5))
        vc.addView(TextView(this).apply {
            text = "Hands-free answer shortcuts (optional)"
            textSize = 13f; setTextColor(cMuted)
        }, lp(t = 14))
        vc.addView(sw("Shake phone to reject", "gesture_shake_answer", false,
            "Shake firmly while the phone is ringing to decline the call. Disabled by default."))
        vc.addView(sw("Double-tap the back of the phone", "gesture_backtap_answer", false,
            "Tap the back twice while ringing. Requires Android phone-call permission; sensor detection varies by phone and case.") { enabled ->
                if (enabled && android.os.Build.VERSION.SDK_INT >= 26 && checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(arrayOf(Manifest.permission.ANSWER_PHONE_CALLS), 78)
                }
            })
        vc.addView(tv("No motion-sensor permission is needed. Android may still block shake-to-reject on phones where CallPilot is not the default dialer. During a ringing call, Volume Down normally silences the ringtone; Power-button behavior depends on your phone.", 12f, cMuted), lp(t = 6))
        vc.addView(btn("Demo incoming call announcement") {
            val demo = Intent(this, AssistantService::class.java).putExtra("preview", true)
            try {
                if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(demo) else startService(demo)
            } catch (e: Exception) {
                Toast.makeText(this, "Could not start the announcement demo: ${e.javaClass.simpleName}", Toast.LENGTH_LONG).show()
            }
        }, lp(t = 8))
        slider(vc, "Speed", "rate", 50, 150, 100, "%")
        slider(vc, "Pitch", "pitch", 50, 150, 100, "%")
        vc.addView(tv("Announcement sound uses your phone's Text-to-speech engine and media volume. Use Test voice to preview the selected language, voice, speed and pitch.", 12f, cMuted), lp(t = 6))
        cardHost = col

        // ---------- activity ----------
        val upd = card("App update")
        upd.addView(tv("Installed: v" + Updater.installedName(this), 13f, cText), lp(t = 8))
        upd.addView(tv("Last released: ${BuildConfig.RELEASE_DATE}", 11f, cMuted), lp(t = 4))
        upd.addView(btn("Check for updates") { Updater.checkNow(this) }, lp(t = 8))


        val scroll = ScrollView(this).apply { setBackgroundColor(cBg); isFillViewport = true; clipToPadding = false; addView(col) }
        scroll.setOnApplyWindowInsetsListener { v, ins ->
            @Suppress("DEPRECATION")
            v.setPadding(0, ins.systemWindowInsetTop, 0, ins.systemWindowInsetBottom)
            ins
        }
        // iPhone-inspired persistent icon dock: keep the four everyday destinations one tap away.
        val dock = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(7), dp(8), dp(7))
            background = shape(Color.WHITE, 24, 1, Color.parseColor("#E5E5EA"))
            elevation = dp(8).toFloat()
        }
        fun dockItem(iconRes: Int, title: String, selected: Boolean = false, action: () -> Unit) {
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                contentDescription = title
                setOnClickListener { action() }
                setPadding(dp(5), dp(3), dp(5), dp(3))
            }
            val icon = ImageView(this).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(if (selected) cPrimary else cMuted)
            }
            item.addView(icon, LinearLayout.LayoutParams(dp(25), dp(25)))
            item.addView(tv(title, 9f, if (selected) cPrimary else cMuted, selected), lp(t = 2))
            dock.addView(item, LinearLayout.LayoutParams(0, dp(48), 1f))
        }
        val shell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cBg)
            setPadding(dp(10), 0, dp(10), dp(5))
        }
        shell.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        dockItem(android.R.drawable.ic_menu_view, "Home", true) { scroll.smoothScrollTo(0, 0) }
        dockItem(android.R.drawable.sym_action_call, "Phone") { startActivity(Intent(this, DialerActivity::class.java)) }
        dockItem(android.R.drawable.ic_menu_myplaces, "Contacts") { startActivity(Intent(this, ContactDirectoryActivity::class.java)) }
        dockItem(android.R.drawable.ic_dialog_email, "Messages") { startActivity(Intent(this, SmsAppActivity::class.java)) }
        shell.addView(dock, LinearLayout.LayoutParams(-1, dp(58)).apply { topMargin = dp(5) })
        setContentView(shell)
        // Prevent labels and controls from colliding on narrow screens or with large
        // Android display/font settings. Single-line text shrinks only as much as needed;
        // multi-line body copy keeps its chosen size and wraps naturally.
        fun applyResponsiveText(parent: View) {
            if (parent is TextView && parent !is EditText) {
                parent.includeFontPadding = true
                parent.breakStrategy = android.text.Layout.BREAK_STRATEGY_HIGH_QUALITY
                parent.hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NORMAL
                if (parent.maxLines == 1 || parent.isSingleLine) {
                    val maxSp = parent.textSize / resources.displayMetrics.scaledDensity
                    val minSp = minOf(10f, maxSp).coerceAtLeast(8f)
                    parent.setAutoSizeTextTypeUniformWithConfiguration(
                        minSp.toInt(), maxSp.toInt().coerceAtLeast(minSp.toInt()), 1,
                        android.util.TypedValue.COMPLEX_UNIT_SP
                    )
                }
            }
            if (parent is ViewGroup) {
                for (i in 0 until parent.childCount) applyResponsiveText(parent.getChildAt(i))
            }
        }
        applyResponsiveText(shell)
        try {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                val f = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                window.insetsController?.setSystemBarsAppearance(f, f)
            }
        } catch (e: Throwable) { }
        tts = TextToSpeech(this) { s -> if (s == TextToSpeech.SUCCESS) refreshVoices() }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == ringtonePickerRequest) {
            if (resultCode != RESULT_OK || data == null) return
            val uris = mutableListOf<Uri>()
            data.clipData?.let { clip -> for (i in 0 until clip.itemCount) uris.add(clip.getItemAt(i).uri) } ?: data.data?.let { uris.add(it) }
            var added = 0
            uris.forEach { uri -> try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val name = contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cur -> if (cur.moveToFirst()) cur.getString(0) else null } ?: "Announcement audio"
                AnnouncementMusic.add(this, uri, name); added++
            } catch (_: Exception) { } }
            Toast.makeText(this, if (added > 0) "Added " + added + " audio file(s)." else "No audio files could be imported.", Toast.LENGTH_LONG).show()
            recreate()
            return
        }
        if (requestCode == 78 && resultCode == Activity.RESULT_OK && data?.data != null) {
            try {
                contentResolver.query(data.data!!,
                    arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
                    null, null, null)?.use { cur ->
                    if (cur.moveToFirst()) {
                        val name = cur.getString(0).orEmpty().ifBlank { "Contact" }
                        val number = cur.getString(1).orEmpty()
                        if (pendingPeopleIsVip) Store.addVip(this, number, name)
                        else Store.addCoworker(this, number, name)
                        Toast.makeText(this, "$name added to " + if (pendingPeopleIsVip) "VIPs" else "coworkers", Toast.LENGTH_SHORT).show()
                        managePeople(pendingPeopleIsVip)
                    }
                }
            } catch (e: Exception) {
                Toast.makeText(this, "Could not read that contact. Check Contacts permission.", Toast.LENGTH_LONG).show()
            }
        }
        if (requestCode == 83 || requestCode == 84) refreshStatus()
    }

    private fun updateVaultStatusBadge() {
        val state=CloudLog.vaultConnectionStatus(this)
        vaultStatusLabel.text=when(state){"syncing"->"Vault syncing…";"synced"->"Vault connected · synced";"connected"->"Vault connected";"error"->"Vault sync issue";else->"Vault not connected"}
        vaultStatusDot.setTextColor(when(state){"syncing"->Color.parseColor("#FFD166");"synced","connected"->Color.parseColor("#B8E2C7");"error"->Color.parseColor("#FF8A80");else->Color.parseColor("#B0BEC5")})
        if(state=="synced") android.animation.ObjectAnimator.ofFloat(vaultStatusDot,"alpha",0.35f,1f).apply{duration=833;repeatCount=android.animation.ValueAnimator.INFINITE;repeatMode=android.animation.ValueAnimator.REVERSE;start()}
    }

    override fun onResume() {
        super.onResume()
        if (!dashboardBuilt) return
        if(::vaultStatusLabel.isInitialized) updateVaultStatusBadge()
        Updater.autoCheck(this)
        resumeDashboardWork()
    }

    private fun startDash() {
        Store.sp(this).registerOnSharedPreferenceChangeListener(prefL)
        ticker.removeCallbacks(tick); ticker.postDelayed(tick, 30_000)
    }

    private fun stopDash() {
        Store.sp(this).unregisterOnSharedPreferenceChangeListener(prefL)
        ticker.removeCallbacks(tick)
    }

    override fun onPause() {
        stopDash(); PickupWidget.refresh(this)
        val ed = Store.sp(this).edit()
        for ((k, e) in fields) ed.putString(k, e.text.toString().trim())
        ed.apply()
        super.onPause()
    }

    override fun onDestroy() {
        tts?.shutdown()
        super.onDestroy()
    }

    private var pendingCall = ""
    private var shownOffline = false

    private fun callNumber(n: String) {
        if (n.none { it.isDigit() }) { Toast.makeText(this, "No number to call", Toast.LENGTH_SHORT).show(); return }
        val uri = Uri.parse("tel:" + Uri.encode(n))
        if (checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) startActivity(Intent(Intent.ACTION_CALL, uri))
        else { pendingCall = n; requestPermissions(arrayOf(Manifest.permission.CALL_PHONE), 77) }
    }

    private var pendingPeopleIsVip = true

    private fun managePeople(isVip: Boolean, skipContactPermissionRequest: Boolean = false) {
        data class Person(val number: String, val name: String) { val key: String get() = Store.key(number) }
        val title = if (isVip) "VIP callers" else "Coworkers"
        val saved = if (isVip) Store.vips(this) else Store.coworkers(this)
        val people = linkedMapOf<String, Person>()
        saved.forEach { (number, name) -> val p = Person(number, name); if (p.key.isNotBlank()) people[p.key] = p }
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
            try {
                contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
                    null, null, "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} COLLATE NOCASE ASC")?.use { cur ->
                    val ni = cur.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                    val pi = cur.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                    while (cur.moveToNext()) {
                        val number = cur.getString(pi).orEmpty().trim()
                        val p = Person(number, cur.getString(ni).orEmpty().ifBlank { "Contact" })
                        if (p.key.isNotBlank() && !people.containsKey(p.key)) people[p.key] = p
                    }
                }
            } catch (_: Exception) { Toast.makeText(this, "Could not read contacts. Check Contacts permission.", Toast.LENGTH_LONG).show() }
        } else if (!skipContactPermissionRequest) {
            pendingPeopleIsVip = isVip
            requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), 79)
            return
        }
        val all = people.values.sortedBy { it.name.lowercase(Locale.ROOT) }
        val selected = saved.map { Store.key(it.first) }.filter { it.isNotBlank() }.toMutableSet()
        var filter = 0
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(8), dp(14), dp(8)) }
        val search = EditText(this).apply {
            hint = "Search by contact name or number"; setSingleLine(true)
            setPadding(dp(12), dp(8), dp(12), dp(8)); background = shape(Color.parseColor("#F8FAFA"), 10, 1)
        }
        panel.addView(search, lp(h = dp(48), b = 7))
        val filters = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val bulk = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val count = TextView(this).apply { textSize = 12f; setTextColor(cMuted) }
        val list = ListView(this).apply { dividerHeight = dp(1) }
        val visible = mutableListOf<Person>()
        fun refreshRows() {
            val q = search.text.toString().trim().lowercase(Locale.ROOT)
            visible.clear()
            visible.addAll(all.filter { p ->
                (q.isBlank() || p.name.lowercase(Locale.ROOT).contains(q) || p.number.lowercase(Locale.ROOT).contains(q)) &&
                    when (filter) { 1 -> p.key in selected; 2 -> p.key !in selected; else -> true }
            })
            count.text = "${selected.size} selected  •  ${visible.size} shown  •  ${all.size} contacts"
            (list.adapter as? android.widget.BaseAdapter)?.notifyDataSetChanged()
        }
        val adapter = object : android.widget.BaseAdapter() {
            override fun getCount() = visible.size
            override fun getItem(position: Int) = visible[position]
            override fun getItemId(position: Int) = getItem(position).key.hashCode().toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val p = getItem(position)
                val row = (convertView as? LinearLayout) ?: LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(5), dp(8), dp(5), dp(8))
                    addView(LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        addView(TextView(this@MainActivity).apply { id = android.R.id.text1; textSize = 14f; setTextColor(cText) })
                        addView(TextView(this@MainActivity).apply { id = android.R.id.text2; textSize = 12f; setTextColor(cMuted) })
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(CheckBox(this@MainActivity).apply { id = android.R.id.checkbox })
                }
                row.findViewById<TextView>(android.R.id.text1).text = p.name
                row.findViewById<TextView>(android.R.id.text2).text = p.number
                val check = row.findViewById<CheckBox>(android.R.id.checkbox)
                check.setOnCheckedChangeListener(null); check.isChecked = p.key in selected
                check.setOnCheckedChangeListener { _, on ->
                    if (on) selected.add(p.key) else selected.remove(p.key)
                    count.text = "${selected.size} selected  •  ${visible.size} shown  •  ${all.size} contacts"
                }
                row.setOnClickListener { check.isChecked = !check.isChecked }
                return row
            }
        }
        list.adapter = adapter
        fun addChip(label: String, value: Int) {
            filters.addView(Button(this).apply {
                text = label; isAllCaps = false; textSize = 11f; minHeight = dp(38); setPadding(dp(5), 0, dp(5), 0)
                setOnClickListener { filter = value; refreshRows() }
            }, LinearLayout.LayoutParams(0, dp(40), 1f).apply { setMargins(dp(2), 0, dp(2), 0) })
        }
        fun addBulk(label: String, action: () -> Unit) {
            bulk.addView(Button(this).apply {
                text = label; isAllCaps = false; textSize = 11f; minHeight = dp(38); setPadding(dp(5), 0, dp(5), 0)
                setOnClickListener { action() }
            }, LinearLayout.LayoutParams(0, dp(40), 1f).apply { setMargins(dp(2), 0, dp(2), 0) })
        }
        addChip("All", 0); addChip("Selected", 1); addChip("Not selected", 2)
        addBulk("Select shown") { visible.forEach { selected.add(it.key) }; refreshRows() }
        addBulk("Clear shown") { visible.forEach { selected.remove(it.key) }; refreshRows() }
        panel.addView(filters, lp(b = 2))
        panel.addView(count, lp(t = 3, b = 2))
        panel.addView(bulk, lp(b = 4))
        panel.addView(list, LinearLayout.LayoutParams(-1, dp(370)))
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) { refreshRows() }
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        })
        refreshRows()
        val dialog = android.app.AlertDialog.Builder(this).setTitle("$title • select multiple")
            .setView(panel).setPositiveButton("Save", null).setNegativeButton("Cancel", null).create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val chosen = all.filter { it.key in selected }
                if (isVip) {
                    saved.forEach { Store.removeVip(this, Store.key(it.first)) }
                    chosen.forEach { Store.addVip(this, it.number, it.name) }
                } else {
                    saved.forEach { Store.removeCoworker(this, Store.key(it.first)) }
                    chosen.forEach { Store.addCoworker(this, it.number, it.name) }
                }
                Toast.makeText(this, "${chosen.size} saved in ${if (isVip) "VIPs" else "Coworkers"}", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        }
        dialog.show()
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
        if (requestCode == 80 && grantResults.any { it != PackageManager.PERMISSION_GRANTED }) {
            Toast.makeText(this, "Torch and Find my device need the Camera and Location permissions shown in Setup.", Toast.LENGTH_LONG).show()
        }
        if (requestCode == 78 && (grantResults.isEmpty() || grantResults[0] != PackageManager.PERMISSION_GRANTED)) {
            Store.sp(this).edit().putBoolean("gesture_backtap_answer", false).apply()
            Toast.makeText(this, "Answer permission was not granted. Double-tap answering has been turned off.", Toast.LENGTH_LONG).show()
            recreate()
        }
        if (requestCode == 79) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                managePeople(pendingPeopleIsVip)
            } else {
                Toast.makeText(this, "Contacts permission is needed to browse your address book. Saved entries remain available.", Toast.LENGTH_LONG).show()
                managePeople(pendingPeopleIsVip, skipContactPermissionRequest = true)
            }
        }
    }
    /** Lets you tick which apps get announced. */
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
            voiceBox.addView(TextView(this).apply {
                text = "No voices installed for this language. Install one in Settings > Text-to-speech."; textSize = 13f; setTextColor(cMuted)
            })
            return
        }
        val names = listOf("Auto (best available)") + list.map {
            "${it.locale.displayName} - ${it.name}${if (it.isNetworkConnectionRequired) " (online)" else ""}"
        }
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
            Triple(perm(Manifest.permission.SEND_SMS), "Send SMS", true),
            Triple(perm(Manifest.permission.RECEIVE_SMS), "Receive SMS (Vault inbox)", true),
            Triple(perm(Manifest.permission.READ_CONTACTS), "Contacts", true),
            Triple(perm(Manifest.permission.ANSWER_PHONE_CALLS), "Answer calls", true),
            Triple(perm(Manifest.permission.READ_PHONE_STATE), "Phone state (SIM detection)", true),
            Triple(perm(Manifest.permission.READ_CALL_LOG), "Call history (missed-call detection)", true),
            Triple(perm(Manifest.permission.POST_NOTIFICATIONS), "Notifications", true),
            Triple(perm(Manifest.permission.CAMERA), "Torch control (Camera permission)", true),
            Triple(perm(Manifest.permission.ACCESS_FINE_LOCATION) || perm(Manifest.permission.ACCESS_COARSE_LOCATION), "Find my device (Location permission)", true),
            Triple(getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_CALL_SCREENING), "Call screening app", true),
            Triple(!getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_SMS), "System Messages remains default (recommended until MMS support)", false),
            Triple(android.os.Build.VERSION.SDK_INT >= 29 && getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_DIALER), "Default Phone app (CallPilot dialer)", true),
            Triple(getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName), "Battery unrestricted", true),
            Triple(Settings.canDrawOverlays(this), "Display over other apps", true))
        statusBox.removeAllViews()
        for ((ok, label, _) in items) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            r.addView(TextView(this).apply {
                text = if (ok) "\u2713" else "\u2717"; setTextColor(Color.WHITE); textSize = 11f; gravity = Gravity.CENTER
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (ok) cOk else cBad) }
            }, LinearLayout.LayoutParams(dp(20), dp(20)).apply { setMargins(0, dp(4), dp(10), dp(4)) })
            r.addView(TextView(this).apply { text = label; textSize = 14f; setTextColor(if (ok) cText else cBad) })
            statusBox.addView(r)
        }
        val voice = Store.sp(this).getString("voice_last", "") ?: ""
        val vTxt = when {
            voice == "ok" -> "Last real call: voice assistant started"
            voice.isBlank() -> "No real call yet (voice not verified)"
            else -> "Last real call: voice $voice. Use the notification buttons."
        }
        statusBox.addView(TextView(this).apply {
            text = vTxt; textSize = 12f; setTextColor(if (voice.isNotBlank() && voice != "ok") cBad else cMuted); setPadding(0, dp(6), 0, 0)
        })
        val good = items.count { it.first }
        readyPill.text = if (good == items.size) "\u2713 All set" else "$good of ${items.size} ready - finish Setup"
        readyPill.background = shape(if (good == items.size) Color.parseColor("#34C759") else Color.parseColor("#E65100"), 20)
        setupCard.visibility = if (good == items.size) View.GONE else View.VISIBLE
    }

}
