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
        if (threadAddress != null) header.addView(button("Back") { threadAddress = null; render() })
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
            list.setOnItemClickListener { _, _, position, _ -> threadAddress = rows[position].first; render() }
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
                    wrap.addView(bubble, ViewGroup.LayoutParams(-2, -2))
                    return wrap
                }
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
        tab(android.R.drawable.ic_menu_myplaces,"Contacts") { startActivity(Intent(this,ContactDirectoryActivity::class.java)); finish() }
        tab(android.R.drawable.ic_dialog_email,"Messages",true) {}
        tab(android.R.drawable.ic_menu_manage,"Profile") { startActivity(Intent(this,MainActivity::class.java).putExtra("show_profile",true)); finish() }
        root.addView(dock,LinearLayout.LayoutParams(-1,dp(58)).apply{topMargin=dp(6)})
        setContentView(root)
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
