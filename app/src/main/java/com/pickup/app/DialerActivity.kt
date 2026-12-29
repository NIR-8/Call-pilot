package com.pickup.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Bundle
import android.provider.CallLog
import android.provider.ContactsContract
import android.telecom.TelecomManager
import android.view.*
import android.widget.*
import java.text.SimpleDateFormat
import java.util.*

/** Dial pad with T9 search over contacts and recents. The pad hides while you scroll. */
class DialerActivity : Activity() {
    private data class Row(val number: String, val name: String, val detail: String, val missed: Boolean)
    private lateinit var number: EditText
    private lateinit var pad: LinearLayout
    private lateinit var fab: TextView
    private var recents = listOf<Row>()
    private var contacts = listOf<Row>()
    private var rows = listOf<Row>()
    private var tone: ToneGenerator? = null
    private val adapter = object : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(p: Int) = rows[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getView(p: Int, old: View?, parent: ViewGroup): View {
            val row = rows[p]
            val box = LinearLayout(this@DialerActivity).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(18), dp(8), dp(12), dp(8)) }
            val info = LinearLayout(this@DialerActivity).apply { orientation = LinearLayout.VERTICAL }
            info.addView(label(row.name, 16f, if (row.missed) Color.rgb(200, 40, 40) else Color.rgb(28, 28, 30)))
            info.addView(label(row.detail, 12f, Color.GRAY))
            box.addView(info, LinearLayout.LayoutParams(0, -2, 1f))
            box.addView(label("📞", 20f, Color.BLACK).apply {
                setPadding(dp(12), dp(10), dp(12), dp(10)); contentDescription = "Call ${row.name}"; setOnClickListener { call(row.number) }
            })
            return box
        }
    }
    private fun dp(v: Int) = (v * resources.displayMetrics.density + .5f).toInt()
    private fun label(t: String, size: Float, color: Int) = TextView(this).apply { text = t; textSize = size; setTextColor(color) }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; fitsSystemWindows = true; setBackgroundColor(Color.WHITE) }
        val body = FrameLayout(this)
        val list = ListView(this).apply { adapter = this@DialerActivity.adapter }
        body.addView(list)
        fab = label("⌨", 28f, Color.WHITE).apply {
            gravity = Gravity.CENTER; setBackgroundColor(Color.rgb(0, 122, 255)); visibility = View.GONE
            contentDescription = "Show dial pad"; setOnClickListener { showPad(true) }
        }
        body.addView(fab, FrameLayout.LayoutParams(dp(60), dp(60), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(18), dp(18)) })
        val historyHeader = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(18), dp(8), dp(18), dp(8)) }
        historyHeader.addView(label("Recent calls", 18f, Color.rgb(28, 28, 30)).apply {
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(0, -2, 1f))
        historyHeader.addView(label("Clear", 14f, Color.rgb(0, 122, 255)).apply {
            setPadding(dp(12), dp(8), dp(4), dp(8)); isClickable = true; isFocusable = true
            contentDescription = "Clear all call history"
            setOnClickListener { confirmClearCallHistory() }
        })
        root.addView(historyHeader, LinearLayout.LayoutParams(-1, -2))
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        list.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(v: AbsListView, s: Int) { if (s == AbsListView.OnScrollListener.SCROLL_STATE_TOUCH_SCROLL) showPad(false) }
            override fun onScroll(v: AbsListView, a: Int, b: Int, c: Int) {}
        })
        list.setOnItemClickListener { _, _, p, _ -> number.setText(rows[p].number); number.setSelection(number.length()); showPad(true) }
        list.setOnItemLongClickListener { _, _, p, _ -> menu(rows[p]); true }

        pad = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), 0, dp(16), dp(6)) }
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        number = EditText(this).apply {
            hint = "Number or T9 name"; textSize = 26f; gravity = Gravity.CENTER; setSingleLine(true); background = null
            showSoftInputOnFocus = false
        }
        top.addView(number, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(label("⌫", 26f, Color.DKGRAY).apply {
            setPadding(dp(14), dp(8), dp(14), dp(8)); contentDescription = "Delete"
            setOnClickListener { val e = number.selectionStart; if (e > 0) number.text.delete(e - 1, e) }
            setOnLongClickListener { number.text.clear(); true }
        })
        pad.addView(top)
        val letters = mapOf('2' to "ABC", '3' to "DEF", '4' to "GHI", '5' to "JKL", '6' to "MNO", '7' to "PQRS", '8' to "TUV", '9' to "WXYZ", '0' to "+")
        "123456789*0#".chunked(3).forEach { line ->
            val h = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            line.forEach { c ->
                val key = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                    isClickable = true; isFocusable = true
                    background = GradientDrawable().apply { setColor(Color.rgb(246,247,250)); cornerRadius = dp(14).toFloat() }
                    setPadding(dp(3), dp(2), dp(3), dp(2))
                    setOnClickListener { press(this, c) }
                    if (c == '0') setOnLongClickListener { number.text.insert(number.selectionStart.coerceAtLeast(0), "+"); true }
                    else if (c in '2'..'9') setOnLongClickListener { useShortDial(c); true }
                }
                key.addView(TextView(this).apply { text = c.toString(); textSize = 20f; gravity = Gravity.CENTER; setTextColor(Color.rgb(28,28,30)); includeFontPadding = false })
                key.addView(TextView(this).apply { text = letters[c] ?: ""; textSize = 9f; gravity = Gravity.CENTER; setTextColor(Color.rgb(110,110,115)); includeFontPadding = false; maxLines = 1 })
                h.addView(key, LinearLayout.LayoutParams(0, dp(50), 1f).apply { setMargins(dp(5), dp(3), dp(5), dp(3)) })
            }
            pad.addView(h)
        }
        pad.addView(label("Call", 18f, Color.WHITE).apply {
            gravity = Gravity.CENTER; setBackgroundColor(Color.rgb(30, 150, 90))
            setOnClickListener { call(number.text.toString()) }
            setOnLongClickListener { chooseSim(number.text.toString()); true }
        }, LinearLayout.LayoutParams(-1, dp(52)))
        root.addView(pad)

        // Keep the approved three-tab navigation from the latest main branch.
        val dock = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            setPadding(dp(8), dp(7), dp(8), dp(7))
            background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(24).toFloat(); setStroke(dp(1), Color.rgb(229,229,234)) }
            elevation = dp(8).toFloat()
        }
        fun tab(icon: Int, title: String, selected: Boolean = false, click: () -> Unit) {
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                isClickable = true; isFocusable = true; contentDescription = title
                setOnClickListener { click() }
            }
            item.addView(ImageView(this).apply {
                setImageResource(icon)
                imageTintList = android.content.res.ColorStateList.valueOf(if (selected) Color.rgb(0,122,255) else Color.rgb(142,142,147))
            }, LinearLayout.LayoutParams(dp(25), dp(25)))
            item.addView(label(title, 10f, if (selected) Color.rgb(0,122,255) else Color.rgb(142,142,147)), LinearLayout.LayoutParams(-2,-2))
            dock.addView(item, LinearLayout.LayoutParams(0, dp(48), 1f))
        }
        tab(android.R.drawable.sym_action_call, "Phone", true) { showPad(true) }
        tab(android.R.drawable.ic_menu_myplaces, "Contacts") { startActivity(Intent(this, ContactDirectoryActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NO_ANIMATION)) }
        tab(android.R.drawable.ic_dialog_email, "Messages") {
            startActivity(Intent(this, SmsAppActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        }
        tab(android.R.drawable.ic_menu_manage, "Profile") {
            startActivity(Intent(this, MainActivity::class.java).putExtra("show_profile", true).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        }
        root.addView(dock, LinearLayout.LayoutParams(-1, dp(58)).apply { topMargin = dp(6) })

        number.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) = filter()
        })
        setContentView(root)
        readIntent(intent)
    }
    override fun onNewIntent(i: Intent) { super.onNewIntent(i); readIntent(i) }
    private fun readIntent(i: Intent) {
        val incoming = i.data?.takeIf { it.scheme == "tel" }?.schemeSpecificPart
            ?: i.getStringExtra("number")
        incoming?.takeIf { it.isNotBlank() }?.let { number.setText(it); number.setSelection(number.length()); showPad(true) }
    }
    override fun onResume() { super.onResume(); tone = try { ToneGenerator(AudioManager.STREAM_DTMF, 60) } catch (_: Exception) { null }; load() }
    override fun onPause() { tone?.release(); tone = null; super.onPause() }

    private fun showPad(show: Boolean) { pad.visibility = if (show) View.VISIBLE else View.GONE; fab.visibility = if (show) View.GONE else View.VISIBLE }
    private fun press(v: View, c: Char) {
        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        if (getSystemService(AudioManager::class.java).ringerMode == AudioManager.RINGER_MODE_NORMAL)
            tone?.startTone(when (c) { '*' -> ToneGenerator.TONE_DTMF_S; '#' -> ToneGenerator.TONE_DTMF_P; else -> c - '0' }, 120)
        number.text.insert(number.selectionStart.coerceAtLeast(0), c.toString())
    }
    private fun t9(name: String) = name.lowercase().split(" ").map { w ->
        w.mapNotNull { ch -> "abcdefghijklmnopqrstuvwxyz".indexOf(ch).takeIf { it >= 0 }?.let { "22233344455566677778889999"[it] } }.joinToString("") }
    private fun filter() {
        val q = number.text.toString().filter { it.isDigit() }
        rows = if (q.isEmpty()) recents else (contacts + recents).filter { r ->
            r.number.filter { it.isDigit() }.contains(q) || t9(r.name).let { w -> w.indices.any { w.drop(it).joinToString("").startsWith(q) } }
        }.distinctBy { it.number.filter { c -> c.isDigit() }.takeLast(10) }
        adapter.notifyDataSetChanged()
    }
    private fun load() {
        Thread {
            val calls = mutableListOf<Row>(); val people = mutableListOf<Row>()
            try {
                if (checkSelfPermission(Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED)
                    contentResolver.query(CallLog.Calls.CONTENT_URI, arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.DATE, CallLog.Calls.TYPE), null, null, CallLog.Calls.DATE + " DESC")?.use { c ->
                        val f = SimpleDateFormat("d MMM, h:mm a", Locale.getDefault())
                        var count = 1
                        var read = 0
                        while (c.moveToNext() && read++ < 300) {
                            val n = c.getString(0).orEmpty(); if (n.isBlank()) continue
                            val last = calls.lastOrNull()
                            if (last != null && last.number == n) {
                                count++
                                calls[calls.lastIndex] = last.copy(detail = last.detail.substringBefore("  ×") + "  ×$count")
                                continue
                            }
                            count = 1
                            val type = c.getInt(3)
                            val kind = when (type) { CallLog.Calls.INCOMING_TYPE -> "Incoming"; CallLog.Calls.OUTGOING_TYPE -> "Outgoing"; CallLog.Calls.MISSED_TYPE -> "Missed"; else -> "Declined" }
                            calls.add(Row(n, c.getString(1).orEmpty().ifBlank { n }, "$kind · ${f.format(Date(c.getLong(2)))}", type == CallLog.Calls.MISSED_TYPE))
                        }
                    }
                if (checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED)
                    contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME), null, null, null)?.use { c ->
                        while (c.moveToNext()) people.add(Row(c.getString(0).orEmpty(), c.getString(1).orEmpty(), c.getString(0).orEmpty(), false))
                    }
            } catch (_: Exception) {}
            runOnUiThread { recents = calls; contacts = people; filter() }
        }.start()
    }
    private fun confirmClearCallHistory() {
        if (checkSelfPermission(Manifest.permission.WRITE_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.WRITE_CALL_LOG), 94)
            return
        }
        AlertDialog.Builder(this).setTitle("Clear call history?")
            .setMessage("This permanently removes call records from the phone call history. It does not delete contacts or CallPilot activity logs.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Clear") { _, _ -> clearCallHistoryNow() }.show()
    }

    private fun clearCallHistoryNow() {
        try {
            val deleted = contentResolver.delete(CallLog.Calls.CONTENT_URI, null, null)
            Store.clearHandled(this)
            Toast.makeText(this, if (deleted > 0) "Call history cleared." else "No call history to clear.", Toast.LENGTH_SHORT).show()
            load()
        } catch (e: SecurityException) {
            Toast.makeText(this, "Android blocked deletion. Set CallPilot as the default Phone app and grant call-log access.", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Could not clear call history: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun deleteCallHistoryEntry(r: Row) {
        if (checkSelfPermission(Manifest.permission.WRITE_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.WRITE_CALL_LOG), 94)
            return
        }
        AlertDialog.Builder(this).setTitle("Delete call records?")
            .setMessage("Remove call records for ${r.name}?")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ ->
                try {
                    val deleted = contentResolver.delete(CallLog.Calls.CONTENT_URI,
                        "${CallLog.Calls.NUMBER}=?", arrayOf(r.number))
                    Toast.makeText(this, if (deleted > 0) "Call records deleted." else "No matching records found.", Toast.LENGTH_SHORT).show()
                    load()
                } catch (e: Exception) {
                    Toast.makeText(this, "Could not delete call records: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }.show()
    }

    private fun menu(r: Row) {
        val blocked = Store.isBlocked(this, r.number)
        val actions = listOf("Call", "Call with SIM…", "Message", "Copy number", "Add to contacts",
            if (blocked) "Unblock number" else "Block number", "Set short dial", "Delete call history")
        AlertDialog.Builder(this).setTitle(r.name).setItems(actions.toTypedArray()) { _, w ->
            try {
                when (w) {
                    0 -> call(r.number)
                    1 -> chooseSim(r.number)
                    2 -> startActivity(Intent(this, SmsAppActivity::class.java).putExtra("address", r.number))
                    3 -> getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("number", r.number))
                    4 -> startActivity(Intent(this, ContactDirectoryActivity::class.java).putExtra("prefill_phone", r.number).putExtra("prefill_name", r.name))
                    5 -> {
                        if (blocked) Store.unblockNumber(this, r.number) else Store.blockNumber(this, r.number)
                        Toast.makeText(this, if (blocked) "Number unblocked." else "Number blocked.", Toast.LENGTH_SHORT).show()
                    }
                    6 -> setShortDial(r)
                    7 -> deleteCallHistoryEntry(r)
                }
            } catch (e: Exception) { Toast.makeText(this, "No app can do that", Toast.LENGTH_SHORT).show() }
        }.show()
    }

    private fun setShortDial(row: Row) {
        val choices = (2..9).map { it.toString() }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Assign short dial")
            .setItems(choices) { _, index ->
                val digit = choices[index]
                Store.sp(this).edit().putString("short_dial_$digit", row.number).apply()
                Toast.makeText(this, "Short dial $digit saved for ${row.name}. Long-press $digit to call.", Toast.LENGTH_LONG).show()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun useShortDial(digit: Char): Boolean {
        val assigned = Store.sp(this).getString("short_dial_$digit", null)
        if (!assigned.isNullOrBlank()) {
            call(assigned)
            return true
        }
        val current = number.text.toString().trim()
        if (current.isNotBlank() && current.any { it.isDigit() }) {
            Store.sp(this).edit().putString("short_dial_$digit", current).apply()
            Toast.makeText(this, "Short dial $digit saved. Long-press $digit to call.", Toast.LENGTH_LONG).show()
            return true
        }
        AlertDialog.Builder(this).setTitle("Short dial $digit is empty")
            .setMessage("Choose a recent caller and use Set short dial, or enter a number first.")
            .setPositiveButton("OK", null).show()
        return true
    }

    private var pendingSimNumber: String? = null
    private var pendingCallNumber: String? = null
    private var pendingCallAccount: android.telecom.PhoneAccountHandle? = null

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
        when (requestCode) {
            91 -> {
                val n = pendingCallNumber
                val account = pendingCallAccount
                pendingCallNumber = null
                pendingCallAccount = null
                if (granted && n != null) call(n, account)
            }
            94 -> { if (granted) confirmClearCallHistory() else Toast.makeText(this, "Call history deletion permission was not granted.", Toast.LENGTH_LONG).show() }
            92 -> {
                val n = pendingSimNumber
                pendingSimNumber = null
                if (n != null) {
                    if (granted) chooseSim(n) else call(n)
                }
            }
        }
    }

    private fun chooseSim(n: String) {
        try {
            if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
                pendingSimNumber = n
                requestPermissions(arrayOf(Manifest.permission.READ_PHONE_STATE), 92)
                return
            }
            val tm = getSystemService(TelecomManager::class.java)
            val sims = tm.callCapablePhoneAccounts
            if (sims.size < 2) { call(n); return }
            AlertDialog.Builder(this).setTitle("Call using")
                .setItems(sims.map { tm.getPhoneAccount(it)?.label?.toString() ?: "SIM" }.toTypedArray()) { _, i -> call(n, sims[i]) }.show()
        } catch (_: SecurityException) { call(n) }
    }
    private fun call(n: String, sim: android.telecom.PhoneAccountHandle? = null) {
        if (n.none { it.isDigit() }) return
        if (checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            pendingCallNumber = n
            pendingCallAccount = sim
            number.setText(n)
            requestPermissions(arrayOf(Manifest.permission.CALL_PHONE), 91)
            return
        }
        try {
            val i = Intent(Intent.ACTION_CALL, Uri.fromParts("tel", n, null))
            if (sim != null) i.putExtra(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, sim)
            startActivity(i)
        } catch (e: Exception) { Toast.makeText(this, "Could not start the call", Toast.LENGTH_LONG).show() }
    }
}