package com.pickup.app

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.*

/** Full-screen OneVault welcome/sign-in and registration pages. */
object VaultUi {
    private val cBg = Color.parseColor("#F2F7F6")
    private val cText = Color.parseColor("#1C1C1E")
    private val cMuted = Color.parseColor("#8E8E93")
    private val cLine = Color.parseColor("#E5E5EA")

    private fun shape(a: Activity, fill: Int, r: Int, stroke: Int = 0) = GradientDrawable().apply {
        val d = a.resources.displayMetrics.density
        setColor(fill); cornerRadius = r * d
        if (stroke > 0) setStroke((stroke * d).toInt().coerceAtLeast(1), cLine)
    }

    /** Returns true when the welcome page was shown (not yet connected). enter() runs after a successful sign-in. */
    fun showWelcomeIfNeeded(a: Activity, enter: () -> Unit): Boolean {
        val prefs = Store.sp(a)
        val state = CloudLog.vaultConnectionStatus(a)
        if (state == "connected" || state == "synced") return false
        val d = a.resources.displayMetrics.density
        fun dp(v: Int) = (v * d + 0.5f).toInt()
        val dialog = Dialog(a)
        val page = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(26), dp(26), dp(26), dp(22)); setBackgroundColor(cBg)
        }
        val scroll = ScrollView(a).apply { isFillViewport = true; addView(page) }
        page.addView(ImageView(a).apply { setImageDrawable(a.packageManager.getApplicationIcon(a.packageName)); scaleType = ImageView.ScaleType.FIT_CENTER },
            LinearLayout.LayoutParams(dp(78), dp(78)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(14) })
        page.addView(TextView(a).apply { text = "WELCOME TO CALLPILOT"; textSize = 23f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER; setTextColor(cText) })
        page.addView(TextView(a).apply { text = "Every Call. Smarter Handling."; textSize = 14f; gravity = Gravity.CENTER; setTextColor(cMuted); setPadding(0, dp(7), 0, dp(18)) })
        val card = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(16)); background = shape(a, Color.WHITE, 18, 1) }
        card.addView(TextView(a).apply { text = "Connect with OneVault"; textSize = 18f; typeface = Typeface.DEFAULT_BOLD; setTextColor(cText) })
        card.addView(TextView(a).apply { text = "Connect OneVault to finish setup and enable secure sync across your NIR8 apps."; textSize = 13f; setTextColor(cMuted); setPadding(0, dp(7), 0, dp(14)) })
        val user = EditText(a).apply {
            hint = "OneVault ID"; setSingleLine(true); setText(prefs.getString("cl_vault_user", ""))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setPadding(dp(14), 0, dp(14), 0); background = shape(a, cBg, 12, 1)
        }
        val pass = EditText(a).apply {
            hint = "OneVault password"; setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setPadding(dp(14), 0, dp(14), 0); background = shape(a, cBg, 12, 1)
        }
        card.addView(user, LinearLayout.LayoutParams(-1, dp(52)).apply { bottomMargin = dp(10) })
        card.addView(pass, LinearLayout.LayoutParams(-1, dp(52)))
        page.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
        val signIn = Button(a).apply { text = "Sign in & sync securely"; isAllCaps = false; textSize = 15f }
        page.addView(signIn, LinearLayout.LayoutParams(-1, dp(54)).apply { bottomMargin = dp(9) })
        signIn.setOnClickListener {
            val id = user.text.toString().trim(); val password = pass.text.toString()
            if (id.isBlank() || password.isBlank()) { Toast.makeText(a, "Enter your OneVault ID and password.", Toast.LENGTH_SHORT).show(); return@setOnClickListener }
            signIn.isEnabled = false; signIn.text = "Connecting..."
            CloudLog.setupVault(a, id, password, "") { ok, result ->
                a.runOnUiThread {
                    Toast.makeText(a, result, Toast.LENGTH_LONG).show()
                    if (ok) {
                        prefs.edit().putBoolean("vault_onboarding_skipped", false).putInt("vault_onboarding_version", 2).apply()
                        dialog.dismiss(); enter()
                    } else { signIn.isEnabled = true; signIn.text = "Sign in & sync securely" }
                }
            }
        }
        page.addView(Button(a).apply {
            text = "Create a new Vault ID"; isAllCaps = false
            setOnClickListener { dialog.dismiss(); showRegistration(a) { showWelcomeIfNeeded(a, enter) } }
        }, LinearLayout.LayoutParams(-1, dp(50)).apply { bottomMargin = dp(8) })
        page.addView(TextView(a).apply { text = "One Vault. One Password. All Your Logins."; textSize = 11f; gravity = Gravity.CENTER; setTextColor(cMuted); setPadding(dp(8), dp(8), dp(8), 0) })
        dialog.setContentView(scroll); dialog.setCancelable(false); dialog.setCanceledOnTouchOutside(false); dialog.show()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        return true
    }

    /** onClosed runs when the registration page is closed (used to show the welcome page again if needed). */
    fun showRegistration(a: Activity, onClosed: () -> Unit) {
        val d = a.resources.displayMetrics.density
        fun dp(v: Int) = (v * d + 0.5f).toInt()
        val dialog = Dialog(a)
        val shell = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(cBg) }
        val header = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(8), dp(12), dp(8)); setBackgroundColor(cText) }
        header.addView(TextView(a).apply { text = "ONEVAULT REGISTRATION"; textSize = 14f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE) }, LinearLayout.LayoutParams(0, dp(48), 1f))
        header.addView(Button(a).apply { text = "Close"; isAllCaps = false; setOnClickListener { dialog.dismiss() } })
        val web = android.webkit.WebView(a).apply {
            settings.javaScriptEnabled = true; settings.domStorageEnabled = true; settings.databaseEnabled = true
            webChromeClient = android.webkit.WebChromeClient(); webViewClient = android.webkit.WebViewClient()
            loadUrl("https://nir-8.github.io/OneVault/?create=1")
        }
        shell.addView(header)
        shell.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        dialog.setContentView(shell)
        dialog.setOnDismissListener { web.destroy(); onClosed() }
        dialog.show()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
    }
}
