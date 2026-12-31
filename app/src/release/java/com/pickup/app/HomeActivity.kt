package com.pickup.app

import android.Manifest
import android.app.Activity
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Date

/** Home screen: a live status card, setup warning and "I'm back". */
class HomeActivity : Activity() {
    private val teal = Color.parseColor("#00796B")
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
        window.statusBarColor = teal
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
            !on -> "Calls are not being handled. Turn it on in Settings."
            missing -> "Some permissions are missing, so calls may not be handled."
            busy -> "Till " + time(until)
            sch != null -> "Till " + time(Store.scheduleEnd(this, sch))
            else -> "Calls ring normally"
        }
        if (Net.offline(this)) detail += "\nOffline: website sync is paused"

        // Rebuild only when something visible changed, so the screen does not flicker.
        val key = "$title|$detail|$busy"
        if (key == shown) return
        shown = key

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(24), px(32), px(24), px(32))
            background = GradientDrawable().apply { cornerRadius = px(20).toFloat(); setColor(teal) }
        }
        card.addView(TextView(this).apply { text = title; textSize = 28f; setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD) })
        card.addView(TextView(this).apply { text = detail; textSize = 17f; setTextColor(Color.WHITE); setPadding(0, px(8), 0, 0) })

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(20), px(20), px(20), px(20))
            setBackgroundColor(Color.parseColor("#F2F7F6"))
        }
        root.addView(card)
        if (missing) root.addView(button("Finish setup", true) { openSettings() }, wide())
        if (busy) root.addView(button("I'm back", false) {
            Store.stopBusy(this)
            PickupWidget.refresh(this)
            render()
        }, wide())
        root.addView(button("Settings", false) { openSettings() }, wide())
        setContentView(root)
    }
}
