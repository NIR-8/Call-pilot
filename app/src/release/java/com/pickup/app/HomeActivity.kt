package com.pickup.app

import android.Manifest
import android.app.Activity
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.view.WindowInsetsController
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Date

/** Home screen: live status, one-tap busy mode and the latest handled calls. */
class HomeActivity : Activity() {
    private val teal = Color.parseColor("#00796B")
    private val ink = Color.parseColor("#14201E")
    private val muted = Color.parseColor("#5F6F6C")
    private val page = Color.parseColor("#F2F7F6")
    private var lastScroll: ScrollView? = null
    private var shown = ""
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, 5_000L)
        }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Heartbeat.schedule(applicationContext)
    }

    override fun onResume() {
        super.onResume()
        handler.post(tick)
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        super.onPause()
    }

    private fun px(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun time(t: Long) = DateFormat.getTimeFormat(this).format(Date(t)) +
        if (DateUtils.isToday(t)) "" else " tomorrow"

    /** True when a permission or the screening role that call handling needs is missing. */
    private fun setupMissing(): Boolean {
        val needed = listOf(Manifest.permission.SEND_SMS, Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.READ_CONTACTS)
        if (needed.any { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }) return true
        return !getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_CALL_SCREENING)
    }

    private fun button(label: String, fill: Boolean, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 16f
        setTextColor(if (fill) Color.WHITE else teal)
        background = GradientDrawable().apply {
            cornerRadius = px(28).toFloat()
            setColor(if (fill) teal else Color.WHITE)
            setStroke(px(1), teal)
        }
        stateListAnimator = null
        setPadding(px(4), 0, px(4), 0)
        setOnClickListener { onClick() }
    }

    private fun wide() = LinearLayout.LayoutParams(-1, px(56)).apply { topMargin = px(12) }

    private fun openSettings() =
        startActivity(Intent(this, MainActivity::class.java).putExtra("show_profile", true))

    private fun render() {
        val on = Store.flag(this, "enabled", true)
        val until = Store.busyUntil(this)
        val busy = until > System.currentTimeMillis()
        val sch = Store.activeSchedule(this)
        val missing = setupMissing()
        val title = when {
            !on -> "CallPilot is off"
            missing -> "Setup needed"
            busy -> "Busy mode on"
            sch != null -> Store.scheduleName(this, sch) + " mode on"
            else -> "Available"
        }
        var detail = when {
            !on -> "Calls are not being handled."
            missing -> "Some permissions are missing, so calls may not be handled."
            busy -> "Till " + time(until)
            sch != null -> "Till " + time(Store.scheduleEnd(this, sch))
            else -> "Calls ring normally"
        }
        if (Net.offline(this)) detail += "\nOffline: website sync is paused"

        val recent = Store.handled(this).take(4)

        // Rebuild only when something visible changed, so the screen does not flicker.
        val key = "$title|$detail|$busy|$on|$missing|$recent"
        if (key == shown) return
        shown = key

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20), px(12), px(20), px(24))
        }
        root.addView(label("CallPilot", 22f, ink, true).apply { setPadding(0, px(8), 0, px(16)) })

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(24), px(28), px(24), px(28))
            background = box(if (on && !missing) teal else Color.parseColor("#455A57"), 20)
        }
        card.addView(label(title, 28f, Color.WHITE, true))
        card.addView(label(detail, 16f, Color.WHITE).apply { setPadding(0, px(6), 0, 0) })
        root.addView(card)

        if (!on) root.addView(button("Turn on CallPilot", true) {
            Store.sp(this).edit().putBoolean("enabled", true).apply()
            changed()
        }, wide())
        else if (missing) root.addView(button("Finish setup", true) { openSettings() }, wide())
        else if (busy) root.addView(button("I'm back", true) { Store.stopBusy(this); changed() }, wide())

        if (on && !missing) {
            root.addView(heading(if (busy) "Change busy time" else "Busy for"))
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            listOf("30 min" to 30, "1 hour" to 60, "2 hours" to 120).forEachIndexed { i, (name, mins) ->
                row.addView(button(name, false) { Store.startBusy(this, mins); changed() },
                    LinearLayout.LayoutParams(0, px(52), 1f).apply { if (i > 0) leftMargin = px(8) })
            }
            root.addView(row)
        }

        root.addView(heading("Recent handled calls"))
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16), px(4), px(16), px(4))
            background = box(Color.WHITE, 16)
        }
        if (recent.isEmpty()) list.addView(label("No handled calls yet. Calls CallPilot answers for you appear here.", 14f, muted)
            .apply { setPadding(0, px(14), 0, px(14)) })
        val stamp = java.text.SimpleDateFormat("d MMM, h:mm a", java.util.Locale.getDefault())
        for ((at, number, what) in recent) {
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, px(10), 0, px(10))
            }
            val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            info.addView(label(Notifier.name(this, number), 16f, ink, true))
            info.addView(label(stamp.format(Date(at)) + "\n" + what, 13f, muted))
            item.addView(info, LinearLayout.LayoutParams(0, -2, 1f))
            if (number.any { it.isDigit() }) item.addView(button("Call", false) {
                startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(number))))
            }, LinearLayout.LayoutParams(px(76), px(44)).apply { leftMargin = px(8) })
            list.addView(item)
        }
        root.addView(list)
        root.addView(button("Settings", false) { openSettings() }, wide().apply { topMargin = px(24) })

        val scroll = ScrollView(this).apply {
            setBackgroundColor(page)
            clipToPadding = false
            addView(root)
            // Android 15+ draws edge to edge: keep content clear of the system bars.
            setOnApplyWindowInsetsListener { v, ins ->
                @Suppress("DEPRECATION")
                v.setPadding(0, ins.systemWindowInsetTop, 0, ins.systemWindowInsetBottom)
                ins
            }
        }
        val y = lastScroll?.scrollY ?: 0
        setContentView(scroll)
        lastScroll = scroll
        scroll.post { scroll.scrollTo(0, y) }
        darkBarIcons()
    }

    private fun changed() {
        PickupWidget.refresh(this)
        render()
    }

    @Suppress("DEPRECATION")
    private fun darkBarIcons() {
        window.statusBarColor = page
        window.navigationBarColor = page
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val f = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(f, f)
        } else window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
    }

    private fun box(color: Int, radius: Int) = GradientDrawable().apply {
        cornerRadius = px(radius).toFloat(); setColor(color)
    }

    private fun label(value: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = value; textSize = size; setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun heading(value: String) = label(value, 15f, ink, true).apply { setPadding(0, px(24), 0, px(10)) }
}
