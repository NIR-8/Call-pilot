package com.pickup.app

import android.app.Activity
import android.app.AlertDialog
import android.app.role.RoleManager
import android.content.ContentValues
import android.content.Intent
import android.os.Bundle
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.provider.Telephony
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.Manifest
import android.content.pm.PackageManager
import android.view.Gravity
import android.view.ViewGroup
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

/** First-party SMS inbox and conversation view. Available fully after the user grants the SMS role. */
class SmsAppActivity : Activity() {
    companion object { private const val REQUEST_SMS_ROLE = 701 }
    private var threadAddress: String? = null
    private var pendingDestination: String? = null
    private var pendingBody: String? = null
    private var pendingDialog: android.app.AlertDialog? = null
    private lateinit var root: LinearLayout
    private var selectingThreads = false
    private val selectedThreads = linkedSetOf<String>()
    private var selectingMessages = false
    private val selectedMessagePositions = linkedSetOf<Int>()
    private val recycleBinKey = "sms_recycle_bin"
    private fun dp(v: Int) = (v * resources.displayMetrics.density + .5f).toInt()
    private val ink = Color.rgb(28, 28, 30)
    private val muted = Color.rgb(142, 142, 147)
    private val teal = Color.rgb(0, 122, 255)
    private fun surface(color: Int, radius: Int = 16, stroke: Int = 0) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat(); if (stroke != 0) setStroke(dp(1), stroke)
    }
    private fun button(label: String, action: () -> Unit) = TextView(this).apply {
        text = label; textSize = 14f; gravity = Gravity.CENTER; setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.WHITE); background = surface(teal, 18); isClickable = true; isFocusable = true
        setPadding(dp(16), dp(13), dp(16), dp(13)); setOnClickListener { action() }
    }
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        purgeExpiredBin()
        val smsRole = getSystemService(RoleManager::class.java)
        if (!smsRole.isRoleHeld(RoleManager.ROLE_SMS)) {
            // CallPilot is SMS-only; MMS is not a product requirement. Request the
            // Android default SMS role so this in-app inbox can own SMS handling.
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q && smsRole.isRoleAvailable(RoleManager.ROLE_SMS)) {
                startActivityForResult(smsRole.createRequestRoleIntent(RoleManager.ROLE_SMS), REQUEST_SMS_ROLE)
            } else {
                Toast.makeText(this, "This Android version cannot grant CallPilot the SMS role.", Toast.LENGTH_LONG).show()
                finish()
            }
            return
        }
        threadAddress = intent.getStringExtra("address")
            ?: intent.data?.schemeSpecificPart?.substringBefore("?")
        render()
    }
    @Deprecated("Deprecated in Android API; retained for broad device compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_SMS_ROLE) {
            val manager = getSystemService(RoleManager::class.java)
            if (manager.isRoleHeld(RoleManager.ROLE_SMS)) {
                threadAddress = intent.getStringExtra("address")
                    ?: intent.data?.schemeSpecificPart?.substringBefore("?")
                render()
            } else {
                Toast.makeText(this, "CallPilot needs the default SMS role to manage your SMS inbox.", Toast.LENGTH_LONG).show()
                finish()
            }
        }
    }

    private fun render() {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(12))
            setBackgroundColor(Color.rgb(242, 242, 247))
        }
        window.statusBarColor = Color.rgb(242, 242, 247)
        window.navigationBarColor = Color.rgb(242, 242, 247)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(TextView(this).apply {
            text = if (threadAddress == null) "Messages" else threadAddress
            textSize = 26f; setTextColor(ink); setTypeface(null, Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (threadAddress != null) {
            header.addView(button("Back") { threadAddress = null; selectingThreads = false; selectingMessages = false; selectedMessagePositions.clear(); render() })
            header.addView(button(if (selectingMessages) "Cancel" else "Select") {
                selectingMessages = !selectingMessages
                selectedMessagePositions.clear()
                render()
            })
            if (selectingMessages) {
                header.addView(button("All") {
                    selectedMessagePositions.clear()
                    selectedMessagePositions.addAll(loadMessages(threadAddress!!).indices)
                    render()
                })
                header.addView(button("Delete (" + selectedMessagePositions.size + ")") {
                    moveSelectedMessagesToBin(threadAddress!!, selectedMessagePositions.toSet())
                })
            }
            header.addView(button("Delete all") { moveThreadsToBin(listOf(threadAddress!!)) })
        } else {
            header.addView(button(if (selectingThreads) "Cancel" else "Select") {
                selectingThreads = !selectingThreads
                selectedThreads.clear()
                render()
            })
            if (selectingThreads) {
                header.addView(button("All") {
                    selectedThreads.clear()
                    selectedThreads.addAll(loadThreads().map { it.first })
                    render()
                })
                header.addView(button("Delete (" + selectedThreads.size + ")") {
                    moveThreadsToBin(selectedThreads.toList())
                })
            }
            header.addView(button("Delete all") { moveThreadsToBin(loadThreads().map { it.first }) })
        }
        header.addView(button("Bin") { showRecycleBin() })
        root.addView(header, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
        if (threadAddress == null) {
            root.addView(button("＋   New message") { compose() }, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(10) })
            val list = ListView(this).apply { divider = null; dividerHeight = dp(8); setSelector(android.R.color.transparent) }
            root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
            val rows = loadThreads()
            list.adapter = object : android.widget.BaseAdapter() {
                override fun getCount() = rows.size
                override fun getItem(position: Int) = rows[position]
                override fun getItemId(position: Int) = position.toLong()
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val row = LinearLayout(this@SmsAppActivity).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(13), dp(12), dp(13), dp(12))
                        background = surface(Color.WHITE, 16)
                    }
                    val avatar = TextView(this@SmsAppActivity).apply {
                        text = rows[position].first.firstOrNull()?.uppercase() ?: "?"
                        gravity = Gravity.CENTER
                        textSize = 17f
                        setTextColor(teal)
                        setTypeface(typeface, Typeface.BOLD)
                        background = surface(Color.rgb(224, 244, 240), 24)
                    }
                    row.addView(avatar, LinearLayout.LayoutParams(dp(44), dp(44)))
                    val info = LinearLayout(this@SmsAppActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(12), 0, 0, 0)
                    }
                    info.addView(TextView(this@SmsAppActivity).apply {
                        text = rows[position].first
                        textSize = 14f
                        setTextColor(ink)
                        setTypeface(typeface, Typeface.BOLD)
                    })
                    info.addView(TextView(this@SmsAppActivity).apply {
                        text = rows[position].second
                        textSize = 12f
                        setTextColor(muted)
                        maxLines = 2
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    })
                    row.addView(info, LinearLayout.LayoutParams(0, -2, 1f))
                    row.addView(TextView(this@SmsAppActivity).apply {
                        text = "›"; textSize = 24f; setTextColor(teal)
                    })
                    return row
                }
            }
            list.setOnItemClickListener { _, _, position, _ ->
                if (selectingThreads) toggleThread(rows[position].first)
                else { threadAddress = rows[position].first; render() }
            }
            list.setOnItemLongClickListener { _, _, position, _ ->
                if (!selectingThreads) selectingThreads = true
                toggleThread(rows[position].first)
                true
            }
        } else {
            val list = ListView(this).apply { divider = null; dividerHeight = dp(8); setSelector(android.R.color.transparent) }
            root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
            val rows = loadMessages(threadAddress!!)
            list.adapter = object : android.widget.BaseAdapter() {
                override fun getCount() = rows.size
                override fun getItem(position: Int) = rows[position]
                override fun getItemId(position: Int) = position.toLong()
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val item = rows[position]
                    val outgoing = item.third != Telephony.Sms.MESSAGE_TYPE_INBOX
                    val wrap = LinearLayout(this@SmsAppActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = if (outgoing) Gravity.END else Gravity.START
                        setPadding(dp(3), dp(2), dp(3), dp(2))
                    }
                    val bubble = TextView(this@SmsAppActivity).apply {
                        text = item.first + "\n" + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(item.second))
                        textSize = 13f
                        setTextColor(if (outgoing) Color.WHITE else ink)
                        setPadding(dp(13), dp(10), dp(13), dp(8))
                        maxWidth = (resources.displayMetrics.widthPixels * .78f).toInt()
                        background = surface(if (outgoing) teal else Color.WHITE, 16)
                    }
                    if (selectingMessages) {
                        wrap.orientation = LinearLayout.HORIZONTAL
                        wrap.addView(CheckBox(this@SmsAppActivity).apply {
                            isChecked = selectedMessagePositions.contains(position)
                            buttonTintList = android.content.res.ColorStateList.valueOf(teal)
                            setOnClickListener { toggleMessagePosition(position) }
                        })
                    }
                    wrap.addView(bubble, ViewGroup.LayoutParams(-2, -2))
                    return wrap
                }
            }
            list.setOnItemClickListener { _, _, position, _ ->
                if (selectingMessages) toggleMessagePosition(position)
            }
            list.setOnItemLongClickListener { _, _, position, _ ->
                if (!selectingMessages) selectingMessages = true
                toggleMessagePosition(position)
                true
            }
            if (rows.isNotEmpty()) list.setSelection(rows.size - 1)
            root.addView(button("Reply   ↗") { compose(threadAddress) }, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(10) })
        }
        val dock = LinearLayout(this).apply {
            orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER
            setPadding(dp(8),dp(7),dp(8),dp(7)); background=surface(Color.WHITE,24,Color.rgb(229,229,234)); elevation=dp(8).toFloat()
        }
        fun tab(icon:Int,title:String,selected:Boolean=false,click:()->Unit) {
            val item=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; gravity=Gravity.CENTER; isClickable=true; isFocusable=true; contentDescription=title; setOnClickListener{click()} }
            item.addView(ImageView(this).apply { setImageResource(icon); imageTintList=android.content.res.ColorStateList.valueOf(if(selected) teal else muted) },LinearLayout.LayoutParams(dp(25),dp(25)))
            item.addView(TextView(this).apply { text=title; textSize=10f; gravity=Gravity.CENTER; setTextColor(if(selected) teal else muted); setTypeface(typeface,if(selected) Typeface.BOLD else Typeface.NORMAL) })
            dock.addView(item,LinearLayout.LayoutParams(0,dp(48),1f))
        }
        tab(android.R.drawable.sym_action_call,"Phone") { startActivity(Intent(this,DialerActivity::class.java)); finish() }
        tab(android.R.drawable.ic_dialog_email,"Messages",true) {}
        tab(android.R.drawable.ic_menu_manage,"Profile") { startActivity(Intent(this,MainActivity::class.java).putExtra("show_profile",true)); finish() }
        root.addView(dock,LinearLayout.LayoutParams(-1,dp(58)).apply{topMargin=dp(6)})
        setContentView(root)
    }


    private fun toggleMessagePosition(position: Int) {
        if (!selectedMessagePositions.add(position)) selectedMessagePositions.remove(position)
        render()
    }

    private fun moveSelectedMessagesToBin(address: String, positions: Set<Int>) {
        if (positions.isEmpty()) {
            Toast.makeText(this, "Select at least one message.", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this).setTitle("Move selected messages to recycle bin?")
            .setMessage("Selected messages are kept for 30 days and can be restored before they expire.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Move") { _, _ ->
                val existing = try { JSONArray(Store.sp(this).getString(recycleBinKey, "[]") ?: "[]") }
                    catch (_: Exception) { JSONArray() }
                val ids = mutableListOf<Long>()
                val deletedAt = System.currentTimeMillis()
                try {
                    contentResolver.query(Telephony.Sms.CONTENT_URI,
                        arrayOf(Telephony.Sms._ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY,
                            Telephony.Sms.DATE, Telephony.Sms.TYPE, Telephony.Sms.READ),
                        Telephony.Sms.ADDRESS + "=?", arrayOf(address), Telephony.Sms.DATE + " ASC")?.use { cursor ->
                        var index = 0
                        while (cursor.moveToNext()) {
                            if (positions.contains(index)) {
                                ids.add(cursor.getLong(0))
                                existing.put(JSONObject().put("address", cursor.getString(1).orEmpty())
                                    .put("body", cursor.getString(2).orEmpty()).put("date", cursor.getLong(3))
                                    .put("type", cursor.getInt(4)).put("read", cursor.getInt(5))
                                    .put("deletedAt", deletedAt))
                            }
                            index++
                        }
                    }
                } catch (e: Exception) {
                    Toast.makeText(this, "Messages could not be archived: " + e.message, Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                Store.sp(this).edit().putString(recycleBinKey, existing.toString()).apply()
                var removed = 0
                ids.forEach { id ->
                    try {
                        if (contentResolver.delete(Telephony.Sms.CONTENT_URI, Telephony.Sms._ID + "=?", arrayOf(id.toString())) > 0) removed++
                    } catch (_: Exception) { }
                }
                selectingMessages = false
                selectedMessagePositions.clear()
                render()
                Toast.makeText(this, removed.toString() + " messages moved to recycle bin.", Toast.LENGTH_LONG).show()
            }.show()
    }

    private fun toggleThread(address: String) {
        if (!selectedThreads.add(address)) selectedThreads.remove(address)
        render()
    }

    /** Archive every SMS in a conversation before removing it from the system inbox. */
    private fun archiveThread(address: String): Int {
        val existing = try { JSONArray(Store.sp(this).getString(recycleBinKey, "[]") ?: "[]") }
            catch (_: Exception) { JSONArray() }
        val ids = mutableListOf<Long>()
        val deletedAt = System.currentTimeMillis()
        try {
            contentResolver.query(Telephony.Sms.CONTENT_URI,
                arrayOf(Telephony.Sms._ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY,
                    Telephony.Sms.DATE, Telephony.Sms.TYPE, Telephony.Sms.READ),
                Telephony.Sms.ADDRESS + "=?", arrayOf(address), Telephony.Sms.DATE + " ASC")?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(Telephony.Sms._ID)
                val addressCol = cursor.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
                val bodyCol = cursor.getColumnIndexOrThrow(Telephony.Sms.BODY)
                val dateCol = cursor.getColumnIndexOrThrow(Telephony.Sms.DATE)
                val typeCol = cursor.getColumnIndexOrThrow(Telephony.Sms.TYPE)
                val readCol = cursor.getColumnIndexOrThrow(Telephony.Sms.READ)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    existing.put(JSONObject()
                        .put("address", cursor.getString(addressCol).orEmpty())
                        .put("body", cursor.getString(bodyCol).orEmpty())
                        .put("date", cursor.getLong(dateCol))
                        .put("type", cursor.getInt(typeCol))
                        .put("read", cursor.getInt(readCol))
                        .put("deletedAt", deletedAt))
                    ids.add(id)
                }
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Conversation could not be archived: " + e.message, Toast.LENGTH_LONG).show()
            return 0
        }
        if (ids.isEmpty()) return 0
        Store.sp(this).edit().putString(recycleBinKey, existing.toString()).apply()
        var removed = 0
        ids.forEach { id ->
            try {
                if (contentResolver.delete(Telephony.Sms.CONTENT_URI, Telephony.Sms._ID + "=?", arrayOf(id.toString())) > 0) removed++
            } catch (_: Exception) { }
        }
        return removed
    }

    private fun moveThreadsToBin(addresses: List<String>) {
        val unique = addresses.distinct().filter { it.isNotBlank() }
        if (unique.isEmpty()) {
            Toast.makeText(this, "Select at least one conversation.", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this).setTitle("Move conversations to recycle bin?")
            .setMessage("Messages are kept here for 30 days and can be restored before they expire.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Move") { _, _ ->
                var moved = 0
                unique.forEach { moved += archiveThread(it) }
                selectingThreads = false
                selectedThreads.clear()
                threadAddress = null
                render()
                Toast.makeText(this, moved.toString() + " messages moved to recycle bin.", Toast.LENGTH_LONG).show()
            }.show()
    }

    private fun purgeExpiredBin() {
        val now = System.currentTimeMillis()
        val cutoff = now - 30L * 24L * 60L * 60L * 1000L
        val source = try { JSONArray(Store.sp(this).getString(recycleBinKey, "[]") ?: "[]") }
            catch (_: Exception) { JSONArray() }
        val keep = JSONArray()
        for (i in 0 until source.length()) {
            val item = source.optJSONObject(i) ?: continue
            if (item.optLong("deletedAt", 0L) >= cutoff) keep.put(item)
        }
        Store.sp(this).edit().putString(recycleBinKey, keep.toString()).apply()
    }

    private fun showRecycleBin() {
        purgeExpiredBin()
        val bin = try { JSONArray(Store.sp(this).getString(recycleBinKey, "[]") ?: "[]") }
            catch (_: Exception) { JSONArray() }
        val count = bin.length()
        AlertDialog.Builder(this).setTitle("Recycle bin · 30 days")
            .setMessage(if (count == 0) "Your recycle bin is empty." else count.toString() + " messages are waiting here. Restore them before 30 days or empty the bin permanently.")
            .setPositiveButton("Restore all") { _, _ -> restoreRecycleBin() }
            .setNeutralButton("Empty bin") { _, _ ->
                Store.sp(this).edit().putString(recycleBinKey, "[]").apply()
                Toast.makeText(this, "Recycle bin emptied.", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null).show()
    }

    private fun restoreRecycleBin() {
        val bin = try { JSONArray(Store.sp(this).getString(recycleBinKey, "[]") ?: "[]") }
            catch (_: Exception) { JSONArray() }
        val remaining = JSONArray()
        var restored = 0
        for (i in 0 until bin.length()) {
            val item = bin.optJSONObject(i) ?: continue
            try {
                val values = ContentValues().apply {
                    put(Telephony.Sms.ADDRESS, item.optString("address"))
                    put(Telephony.Sms.BODY, item.optString("body"))
                    put(Telephony.Sms.DATE, item.optLong("date"))
                    put(Telephony.Sms.TYPE, item.optInt("type"))
                    put(Telephony.Sms.READ, item.optInt("read", 1))
                }
                if (contentResolver.insert(Telephony.Sms.CONTENT_URI, values) != null) restored++
                else remaining.put(item)
            } catch (_: Exception) { remaining.put(item) }
        }
        Store.sp(this).edit().putString(recycleBinKey, remaining.toString()).apply()
        render()
        Toast.makeText(this, restored.toString() + " messages restored.", Toast.LENGTH_LONG).show()
    }

    private fun loadThreads(): List<Pair<String,String>> {
        val map = linkedMapOf<String, Pair<Long,String>>()
        try {
            contentResolver.query(Telephony.Sms.CONTENT_URI, arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
                null, null, Telephony.Sms.DATE + " DESC")?.use { c ->
                val ai=c.getColumnIndexOrThrow(Telephony.Sms.ADDRESS); val bi=c.getColumnIndexOrThrow(Telephony.Sms.BODY); val di=c.getColumnIndexOrThrow(Telephony.Sms.DATE)
                while(c.moveToNext()) { val a=c.getString(ai).orEmpty(); if(a.isNotBlank() && !map.containsKey(a)) map[a]=c.getLong(di) to c.getString(bi).orEmpty() }
            }
        } catch (_: SecurityException) { Toast.makeText(this, "Set CallPilot as the default SMS app first.", Toast.LENGTH_LONG).show() }
        return map.map { it.key to it.value.second }
    }
    private fun loadMessages(address: String): List<Triple<String,Long,Int>> {
        val out= mutableListOf<Triple<String,Long,Int>>()
        try {
            contentResolver.query(Telephony.Sms.CONTENT_URI, arrayOf(Telephony.Sms.BODY,Telephony.Sms.DATE,Telephony.Sms.TYPE),
                "${Telephony.Sms.ADDRESS}=?", arrayOf(address), Telephony.Sms.DATE + " ASC")?.use { c ->
                while(c.moveToNext()) out.add(Triple(c.getString(0).orEmpty(),c.getLong(1),c.getInt(2)))
            }
        } catch (_: SecurityException) { Toast.makeText(this, "SMS access is not available.", Toast.LENGTH_LONG).show() }
        return out
    }
    private fun chooseSubscriptionAndSend(dest: String, text: String, dialog: android.app.AlertDialog) {
        val subscriptions = try { getSystemService(SubscriptionManager::class.java).activeSubscriptionInfoList.orEmpty() }
        catch (_: Exception) { emptyList() }
        if (subscriptions.size > 1) {
            AlertDialog.Builder(this).setTitle("Send using SIM")
                .setItems(subscriptions.map { it.displayName.toString() }.toTypedArray()) { _, which ->
                    sendMessage(dest, text, subscriptions[which].subscriptionId, dialog)
                }.setNegativeButton("Cancel", null).show()
        } else {
            val subId = subscriptions.firstOrNull()?.subscriptionId ?: SubscriptionManager.getDefaultSmsSubscriptionId()
            sendMessage(dest, text, subId, dialog)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 93) {
            val dest = pendingDestination; val body = pendingBody; val dialog = pendingDialog
            pendingDestination = null; pendingBody = null; pendingDialog = null
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED && dest != null && body != null && dialog != null)
                chooseSubscriptionAndSend(dest, body, dialog)
            else Toast.makeText(this, "SIM selection permission was not granted. Choose the default SMS SIM in Android settings.", Toast.LENGTH_LONG).show()
        }
    }

    private fun sendMessage(dest: String, text: String, subscriptionId: Int, dialog: android.app.AlertDialog) {
        try {
            val manager = if (android.os.Build.VERSION.SDK_INT >= 31 && subscriptionId >= 0)
                getSystemService(SmsManager::class.java).createForSubscriptionId(subscriptionId)
            else if (subscriptionId >= 0) SmsManager.getSmsManagerForSubscriptionId(subscriptionId)
            else SmsManager.getDefault()
            val parts = manager.divideMessage(text)
            if (parts.size > 1) manager.sendMultipartTextMessage(dest, null, parts, null, null)
            else manager.sendTextMessage(dest, null, text, null, null)
            val values = ContentValues().apply { put(Telephony.Sms.ADDRESS,dest); put(Telephony.Sms.BODY,text); put(Telephony.Sms.DATE,System.currentTimeMillis()); put(Telephony.Sms.TYPE,Telephony.Sms.MESSAGE_TYPE_SENT); put(Telephony.Sms.READ,1) }
            contentResolver.insert(Telephony.Sms.Sent.CONTENT_URI, values)
            CloudLog.recordOutgoingSms(this, dest, text, System.currentTimeMillis())
            dialog.dismiss(); threadAddress = dest; render()
        } catch (e: Exception) { Toast.makeText(this, "Message could not be sent: ${e.message}", Toast.LENGTH_LONG).show() }
    }
    private fun compose(address: String? = null) {
        val box=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(16),dp(8),dp(16),0) }
        val to=EditText(this).apply { hint="Phone number"; setSingleLine(true); setText(address.orEmpty()) }
        val body=EditText(this).apply { hint="Write a message"; minLines=3; gravity=Gravity.TOP }
        box.addView(to); box.addView(body)
        AlertDialog.Builder(this).setTitle("New message").setView(box)
            .setNegativeButton("Cancel",null).setPositiveButton("Send",null).show().also { dialog ->
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val dest=to.text.toString().trim(); val text=body.text.toString()
                    if(dest.isBlank() || text.isBlank()) { Toast.makeText(this,"Enter a number and message.",Toast.LENGTH_SHORT).show(); return@setOnClickListener }
                    if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
                        pendingDestination = dest; pendingBody = text; pendingDialog = dialog
                        requestPermissions(arrayOf(Manifest.permission.READ_PHONE_STATE), 93)
                    } else chooseSubscriptionAndSend(dest, text, dialog)
                }
            }
    }
}
