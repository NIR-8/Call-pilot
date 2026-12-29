package com.pickup.app

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Intent
import android.os.Bundle
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.provider.Telephony
import android.app.role.RoleManager
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.Manifest
import android.content.pm.PackageManager
import android.view.Gravity
import android.view.ViewGroup
import android.widget.*
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/** SMS inbox companion. Android's default messaging app remains responsible for MMS delivery. */
class SmsAppActivity : Activity() {
    companion object { private const val REQUEST_READ_SMS = 702 }
    private data class MessageRow(val id: Long, val body: String, val date: Long, val type: Int, val status: Int, val read: Int)
    private var threadAddress: String? = null
    private var showTrash = false
    private var selectionMode = false
    private val selectedAddresses = linkedSetOf<String>()
    private var knownContacts = listOf<Pair<String, String>>()
    private var pendingDestination: String? = null
    private var pendingBody: String? = null
    private var pendingDialog: android.app.AlertDialog? = null
    private var activeDraftKey = "draft_new"
    private var draftOriginKey = "draft_new"
    private var draftSendSucceeded = false
    private lateinit var root: LinearLayout
    private val undoHandler = Handler(Looper.getMainLooper())
    private var undoRunnable: Runnable? = null
    private var undoBar: View? = null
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
        // CallPilot does not claim the system SMS/MMS role. Android's existing
        // default messaging app remains responsible for carrier delivery, especially MMS.
        if (checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.READ_SMS), REQUEST_READ_SMS)
            return
        }
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), 703)
            return
        }
        threadAddress = intent.getStringExtra("address")
            ?: intent.data?.schemeSpecificPart?.substringBefore("?")
        render()
    }
    private fun render() {
        undoRunnable?.let { undoHandler.removeCallbacks(it) }
        undoRunnable = null
        undoBar = null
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
            text = if (threadAddress == null) "Messages • " + unreadCount() + " unread" else threadAddress
            textSize = 26f; setTextColor(ink); setTypeface(null, Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (threadAddress != null) {
            header.addView(button("Back") { threadAddress = null; render() })
        } else if (selectionMode) {
            header.addView(button(if (showTrash) "Restore " + selectedAddresses.size else "Move to Trash " + selectedAddresses.size) {
                if (showTrash) restoreSelected() else moveSelectedToTrash()
            })
            header.addView(button("All") {
                selectedAddresses.clear()
                selectedAddresses.addAll((if (showTrash) loadTrashThreads() else loadThreads()).map { it.first })
                render()
            })
            header.addView(button("Cancel") { selectionMode = false; selectedAddresses.clear(); render() })
        } else {
            header.addView(button(if (showTrash) "Inbox" else "Trash") { showTrash = !showTrash; render() })
            if (showTrash) header.addView(button("Empty Trash") { confirmEmptyTrash() })
            if (!showTrash) header.addView(button("Select") { selectionMode = true; render() })
        }
        root.addView(header, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
        if (threadAddress == null) {
            val search = EditText(this).apply {
                hint = "Search contacts, numbers or messages"
                setSingleLine(true); textSize = 15f
                setPadding(dp(14), dp(8), dp(14), dp(8))
                background = surface(Color.WHITE, 13, Color.rgb(229, 229, 234))
            }
            if (showTrash) root.addView(TextView(this).apply {
                text = "Recycle bin • 30-day hold. Older messages are purged only when CallPilot has the default SMS role; otherwise they stay safely hidden. Newer messages from the same number stay in Inbox."
                textSize = 12f; setTextColor(muted); setPadding(dp(4), 0, dp(4), dp(8))
            })
            if (!showTrash && !selectionMode) {
                root.addView(search, LinearLayout.LayoutParams(-1, dp(48)).apply { bottomMargin = dp(8) })
                root.addView(button("＋   New message") { compose() }, LinearLayout.LayoutParams(-1, dp(50)).apply { bottomMargin = dp(10) })
            }
            val list = ListView(this).apply { divider = null; dividerHeight = dp(8); setSelector(android.R.color.transparent) }
            root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
            val rows = if (showTrash) loadTrashThreads() else loadThreads()
            val visibleRows = rows.toMutableList()
            val adapter = object : android.widget.BaseAdapter() {
                override fun getCount() = visibleRows.size
                override fun getItem(position: Int) = visibleRows[position]
                override fun getItemId(position: Int) = getItem(position).first.hashCode().toLong()
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val item = getItem(position)
                    val row = LinearLayout(this@SmsAppActivity).apply {
                        gravity = Gravity.CENTER_VERTICAL; setPadding(dp(13), dp(12), dp(13), dp(12))
                        background = surface(Color.WHITE, 16)
                    }
                    val avatar = TextView(this@SmsAppActivity).apply {
                        text = item.second.firstOrNull()?.uppercase() ?: "?"
                        gravity = Gravity.CENTER; textSize = 17f; setTextColor(teal)
                        setTypeface(typeface, Typeface.BOLD); background = surface(Color.rgb(224, 244, 240), 24)
                    }
                    row.addView(avatar, LinearLayout.LayoutParams(dp(44), dp(44)))
                    if (selectionMode) row.addView(CheckBox(this@SmsAppActivity).apply {
                        isClickable = false; isFocusable = false; isChecked = item.first in selectedAddresses
                    })
                    val info = LinearLayout(this@SmsAppActivity).apply {
                        orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0)
                    }
                    info.addView(TextView(this@SmsAppActivity).apply {
                        text = item.second; textSize = 14f; setTextColor(ink); setTypeface(typeface, Typeface.BOLD)
                    })
                    info.addView(TextView(this@SmsAppActivity).apply {
                        text = item.third; textSize = 12f; setTextColor(muted); maxLines = 2
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    })
                    row.addView(info, LinearLayout.LayoutParams(0, -2, 1f))
                    row.addView(TextView(this@SmsAppActivity).apply { text = if (selectionMode) "" else "›"; textSize = 24f; setTextColor(teal) })
                    row.setOnClickListener {
                        if (selectionMode) {
                            if (!selectedAddresses.add(item.first)) selectedAddresses.remove(item.first)
                            list.invalidateViews()
                        } else {
                            if (item.third == "Start a conversation") compose(item.first)
                            else { if (!showTrash) markThreadRead(item.first); threadAddress = item.first; render() }
                        }
                    }
                    row.setOnLongClickListener {
                        if (item.third == "Start a conversation") false
                        else { selectionMode = true; selectedAddresses.add(item.first); render(); true }
                    }
                    return row
                }
            }
            list.adapter = adapter
            fun filterThreads(query: String) {
                val q = query.trim().lowercase(Locale.ROOT)
                visibleRows.clear()
                if (q.isBlank()) {
                    visibleRows.addAll(rows)
                } else {
                    visibleRows.addAll(rows.filter {
                        it.first.lowercase(Locale.ROOT).contains(q) ||
                            it.second.lowercase(Locale.ROOT).contains(q) ||
                            it.third.lowercase(Locale.ROOT).contains(q)
                    })
                    val existing = rows.map { numberKeyForSearch(it.first) }.toSet()
                    knownContacts.asSequence()
                        .filter { (address, name) ->
                            numberKeyForSearch(address) !in existing &&
                                (name.lowercase(Locale.ROOT).contains(q) || address.lowercase(Locale.ROOT).contains(q))
                        }
                        .take(40)
                        .forEach { (address, name) -> visibleRows.add(Triple(address, name, "Start a conversation")) }
                }
                adapter.notifyDataSetChanged()
            }
            if (!showTrash && !selectionMode) search.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { filterThreads(s?.toString().orEmpty()) }
                override fun afterTextChanged(s: android.text.Editable?) {}
            })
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
                    val outgoing = item.type != Telephony.Sms.MESSAGE_TYPE_INBOX
                    val wrap = LinearLayout(this@SmsAppActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = if (outgoing) Gravity.END else Gravity.START
                        setPadding(dp(3), dp(2), dp(3), dp(2))
                    }
                    val bubble = TextView(this@SmsAppActivity).apply {
                        text = item.body + "\n" + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(item.date)) + "\n" + messageStatus(item)
                        textSize = 13f
                        setTextColor(if (outgoing) Color.WHITE else ink)
                        setPadding(dp(13), dp(10), dp(13), dp(8))
                        maxWidth = (resources.displayMetrics.widthPixels * .78f).toInt()
                        background = surface(if (outgoing) teal else Color.WHITE, 16)
                    }
                    wrap.addView(bubble, ViewGroup.LayoutParams(-2, -2))
                    bubble.setOnLongClickListener { showMessageActions(item); true }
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
        tab(android.R.drawable.ic_dialog_email,"Messages",true) {}
        tab(android.R.drawable.ic_menu_manage,"Profile") { startActivity(Intent(this,MainActivity::class.java).putExtra("show_profile",true)); finish() }
        root.addView(dock,LinearLayout.LayoutParams(-1,dp(58)).apply{topMargin=dp(6)})
        setContentView(root)
    }
    /** Snapshot provider dates alongside IDs so recycled row IDs cannot target newer messages. */
    private fun trashDateMap(): LinkedHashMap<Long, Long> {
        val result = linkedMapOf<Long, Long>()
        getSharedPreferences("callpilot_messages", MODE_PRIVATE)
            .getString("trash_dates", "").orEmpty().lineSequence().forEach { line ->
                val parts = line.split("|", limit = 2)
                if (parts.size == 2) {
                    val id = parts[0].toLongOrNull() ?: 0L
                    val date = parts[1].toLongOrNull() ?: 0L
                    if (id > 0L && date > 0L) result[id] = date
                }
            }
        return result
    }

    private fun saveTrashDateMap(map: Map<Long, Long>) {
        val raw = map.entries.joinToString("\n") { "${it.key}|${it.value}" }
        getSharedPreferences("callpilot_messages", MODE_PRIVATE).edit().putString("trash_dates", raw).apply()
    }

    /** Null means the provider query failed; an empty map means it succeeded and found no rows. */
    private fun currentSmsDates(ids: Collection<Long>): Map<Long, Long>? {
        if (ids.isEmpty()) return emptyMap()
        val found = linkedMapOf<Long, Long>()
        return try {
            ids.toList().chunked(400).forEach { batch ->
                val marks = batch.joinToString(",") { "?" }
                val cursor = contentResolver.query(Telephony.Sms.CONTENT_URI,
                    arrayOf(Telephony.Sms._ID, Telephony.Sms.DATE),
                    "${Telephony.Sms._ID} IN ($marks)", batch.map { it.toString() }.toTypedArray(), null)
                    ?: return null
                cursor.use { cur -> while (cur.moveToNext()) found[cur.getLong(0)] = cur.getLong(1) }
            }
            found
        } catch (_: Exception) { null }
    }

    /** Null means deletion failed; callers must retain Trash metadata in that case. */
    private fun deleteExactSmsRows(expectedDates: Map<Long, Long>): Int? {
        var deleted = 0
        return try {
            expectedDates.entries.toList().chunked(250).forEach { batch ->
                if (batch.isEmpty()) return@forEach
                val selection = batch.joinToString(" OR ") { "(${Telephony.Sms._ID}=? AND ${Telephony.Sms.DATE}=?)" }
                val args = batch.flatMap { listOf(it.key.toString(), it.value.toString()) }.toTypedArray()
                deleted += contentResolver.delete(Telephony.Sms.CONTENT_URI, selection, args)
            }
            deleted
        } catch (_: Exception) { null }
    }

    /** Trash is indexed by provider row ID plus original DATE. Provider failures never rewrite saved Trash. */
    private fun trashMap(): LinkedHashMap<Long, Long> {
        val now = System.currentTimeMillis()
        val prefs = getSharedPreferences("callpilot_messages", MODE_PRIVATE)
        val raw = prefs.getString("trash", "").orEmpty()
        val result = linkedMapOf<Long, Long>()
        val dates = trashDateMap()
        val legacyAddresses = mutableListOf<Pair<Long, String>>()
        raw.lineSequence().forEach { line ->
            val split = line.split("|", limit = 2)
            if (split.size == 2) {
                val stamp = split[0].toLongOrNull() ?: 0L
                val value = split[1]
                val id = if (value.startsWith("m:")) value.substringAfter("m:").toLongOrNull() else null
                if (stamp > 0L && stamp <= now) {
                    if (id != null && id > 0L) result[id] = stamp
                    else {
                        val address = android.net.Uri.decode(value)
                        if (address.isNotBlank()) legacyAddresses.add(stamp to address)
                    }
                }
            }
        }
        var migrationComplete = true
        legacyAddresses.forEach { (stamp, address) ->
            if (!migrationComplete) return@forEach
            try {
                val cursor = contentResolver.query(Telephony.Sms.CONTENT_URI,
                    arrayOf(Telephony.Sms._ID, Telephony.Sms.DATE),
                    "${Telephony.Sms.ADDRESS}=?", arrayOf(address), null)
                    ?: run { migrationComplete = false; return@forEach }
                cursor.use { cur ->
                    while (cur.moveToNext()) if (cur.getLong(1) <= stamp) {
                        val id = cur.getLong(0)
                        result[id] = stamp
                        dates[id] = cur.getLong(1)
                    }
                }
            } catch (_: Exception) { migrationComplete = false }
        }
        if (!migrationComplete) return result

        val currentDates = currentSmsDates(result.keys) ?: return result
        result.keys.toList().forEach { id ->
            val currentDate = currentDates[id]
            if (currentDate == null) {
                result.remove(id); dates.remove(id)
            } else {
                val expectedDate = dates[id]
                if (expectedDate != null && expectedDate != currentDate) {
                    result.remove(id); dates.remove(id)
                }
            }
        }
        val expiredIds = result.filterValues { now - it >= 30L * 24 * 60 * 60 * 1000 }.keys.toList()
        if (expiredIds.isNotEmpty()) {
            val roleHeld = try { getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_SMS) } catch (_: Exception) { false }
            if (roleHeld) {
                val expected = expiredIds.mapNotNull { id -> dates[id]?.let { id to it } }.toMap()
                if (deleteExactSmsRows(expected) != null) {
                    val after = currentSmsDates(expected.keys)
                    if (after != null) expected.forEach { (id, date) ->
                        if (after[id] != date) { result.remove(id); dates.remove(id) }
                    }
                }
            }
        }
        saveTrashDateMap(dates)
        val cleaned = result.entries.joinToString("\n") { "${it.value}|m:${it.key}" }
        if (cleaned != raw) prefs.edit().putString("trash", cleaned).apply()
        return result
    }

    private fun saveTrash(map: Map<Long, Long>) {
        val prefs = getSharedPreferences("callpilot_messages", MODE_PRIVATE)
        // Keep legacy address-based entries until their provider migration has succeeded.
        // A failed migration query must not let Undo/Restore/Move discard hidden messages.
        val legacyEntries = prefs.getString("trash", "").orEmpty().lineSequence()
            .filter { line ->
                val value = line.substringAfter("|", "")
                line.contains("|") && !value.startsWith("m:") && value.isNotBlank()
            }.toList()
        val currentEntries = map.entries.map { "${it.value}|m:${it.key}" }
        prefs.edit().putString("trash", (currentEntries + legacyEntries).joinToString("\n")).apply()
    }

    private fun messageIdsForAddresses(addresses: Set<String>): Set<Long> {
        if (addresses.isEmpty()) return emptySet()
        val ids = linkedSetOf<Long>()
        try {
            contentResolver.query(Telephony.Sms.CONTENT_URI,
                arrayOf(Telephony.Sms._ID, Telephony.Sms.ADDRESS), null, null, null)?.use { cur ->
                while (cur.moveToNext()) if (cur.getString(1).orEmpty() in addresses) ids.add(cur.getLong(0))
            }
        } catch (_: Exception) { }
        return ids
    }

    private fun moveSelectedToTrash() {
        if (selectedAddresses.isEmpty()) return
        val ids = messageIdsForAddresses(selectedAddresses)
        if (ids.isEmpty()) {
            Toast.makeText(this, "No messages to move.", Toast.LENGTH_SHORT).show()
            return
        }
        val verifiedDates = currentSmsDates(ids)
        if (verifiedDates == null || verifiedDates.keys != ids) {
            Toast.makeText(this, "Could not verify messages with Android. Nothing was moved.", Toast.LENGTH_LONG).show()
            return
        }
        val map = trashMap()
        val dates = trashDateMap()
        // Undo must remove only rows newly added by this action, never older Trash entries.
        val newlyTrashedIds = ids - map.keys
        val stamp = System.currentTimeMillis()
        newlyTrashedIds.forEach { id -> map[id] = stamp }
        verifiedDates.forEach { (id, date) -> dates.putIfAbsent(id, date) }
        saveTrashDateMap(dates)
        saveTrash(map)
        selectedAddresses.clear()
        selectionMode = false
        showTrash = false
        render()
        if (newlyTrashedIds.isNotEmpty()) showUndoBar(newlyTrashedIds)
    }

    private fun showUndoBar(ids: Set<Long>) {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(7), dp(12), dp(7))
            setBackgroundColor(Color.rgb(38, 43, 52))
        }
        bar.addView(TextView(this).apply {
            text = "Moved to Trash"
            textSize = 13f
            setTextColor(Color.WHITE)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(TextView(this).apply {
            text = "UNDO"
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.rgb(145, 210, 255))
            setPadding(dp(14), dp(8), dp(8), dp(8))
            isClickable = true
            setOnClickListener {
                val map = trashMap()
                val dates = trashDateMap()
                ids.forEach { map.remove(it); dates.remove(it) }
                saveTrashDateMap(dates)
                saveTrash(map)
                undoRunnable?.let { undoHandler.removeCallbacks(it) }
                undoBar?.let { root.removeView(it) }
                undoRunnable = null
                undoBar = null
                render()
            }
        })
        undoBar = bar
        root.addView(bar, (root.childCount - 1).coerceAtLeast(0))
        val timeout = Runnable {
            undoBar?.let { if (it.parent === root) root.removeView(it) }
            undoRunnable = null
            undoBar = null
        }
        undoRunnable = timeout
        undoHandler.postDelayed(timeout, 4500L)
    }

    private fun restoreSelected() {
        val map = trashMap()
        val dates = trashDateMap()
        val ids = messageIdsForAddresses(selectedAddresses)
        ids.forEach { map.remove(it); dates.remove(it) }
        saveTrashDateMap(dates)
        saveTrash(map)
        selectedAddresses.clear()
        selectionMode = false
        showTrash = true
        render()
    }

    private fun loadTrashThreads(): List<Triple<String, String, String>> {
        val trashedIds = trashMap().keys
        val names = loadThreads(includeTrashed = true).associate { it.first to it.second }
        val previews = linkedMapOf<String, String>()
        try {
            contentResolver.query(Telephony.Sms.CONTENT_URI,
                arrayOf(Telephony.Sms._ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY),
                null, null, Telephony.Sms.DATE + " DESC")?.use { cur ->
                while (cur.moveToNext()) {
                    val id = cur.getLong(0)
                    val address = cur.getString(1).orEmpty()
                    if (id in trashedIds && address.isNotBlank() && !previews.containsKey(address)) {
                        previews[address] = cur.getString(2).orEmpty()
                    }
                }
            }
        } catch (_: Exception) { }
        return previews.map { (address, preview) ->
            Triple(address, names[address] ?: address, preview)
        }
    }

    private fun confirmEmptyTrash() {
        val ids = trashMap().keys.toList()
        if (ids.isEmpty()) {
            Toast.makeText(this, "Trash is already empty.", Toast.LENGTH_SHORT).show()
            return
        }
        val roles = getSystemService(RoleManager::class.java)
        if (!roles.isRoleHeld(RoleManager.ROLE_SMS)) {
            Toast.makeText(this,
                "Permanent deletion requires the default SMS role. CallPilot does not offer that role until full MMS support is implemented.",
                Toast.LENGTH_LONG).show()
            return
        }
        AlertDialog.Builder(this).setTitle("Empty Trash permanently?")
            .setMessage("Only the exact message records currently in Trash will be deleted. Newer messages from the same number will not be touched.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete permanently") { _, _ ->
                try {
                    val dates = trashDateMap()
                    val expected = ids.mapNotNull { id -> dates[id]?.let { id to it } }.toMap()
                    val deleted = deleteExactSmsRows(expected)
                        ?: throw IllegalStateException("Android refused the delete request")
                    val after = currentSmsDates(ids)
                        ?: throw IllegalStateException("Could not verify the result; Trash was left unchanged")
                    val map = trashMap()
                    val dateMap = trashDateMap()
                    expected.forEach { (id, date) ->
                        if (after[id] != date) { map.remove(id); dateMap.remove(id) }
                    }
                    // ID-only legacy entries are retained because their original dates are
                    // unknowable; deleting them could target a newer message after ID reuse.
                    ids.filter { it !in expected && !after.containsKey(it) }
                        .forEach { map.remove(it); dateMap.remove(it) }
                    saveTrashDateMap(dateMap)
                    saveTrash(map)
                    selectedAddresses.clear()
                    selectionMode = false
                    render()
                    Toast.makeText(this, "Permanently deleted $deleted message(s).", Toast.LENGTH_LONG).show()
                } catch (e: Exception) {
                    Toast.makeText(this, "Trash deletion failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }.show()
    }

    private fun numberKeyForSearch(value: String) = value.filter { it.isDigit() }.takeLast(10)

    private fun loadThreads(includeTrashed: Boolean = false): List<Triple<String,String,String>> {
        fun numberKey(value: String) = value.filter { it.isDigit() }.takeLast(10)
        val names = HashMap<String, String>()
        val contacts = linkedMapOf<String, String>()
        try {
            contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
                null, null, null)?.use { c ->
                val ni = c.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val pi = c.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (c.moveToNext()) {
                    val key = numberKey(c.getString(pi).orEmpty())
                    val name = c.getString(ni).orEmpty().trim()
                    val address = c.getString(pi).orEmpty().trim()
                    if (key.isNotBlank() && name.isNotBlank()) {
                        if (!names.containsKey(key)) names[key] = name
                        if (address.isNotBlank()) contacts.putIfAbsent(address, name)
                    }
                }
            }
        } catch (_: SecurityException) { /* Number search still works without Contacts permission. */ }
        knownContacts = contacts.map { it.key to it.value }
        val map = linkedMapOf<String, String>()
        val trashedIds = if (includeTrashed) emptySet() else trashMap().keys
        try {
            contentResolver.query(Telephony.Sms.CONTENT_URI,
                arrayOf(Telephony.Sms._ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY),
                null, null, Telephony.Sms.DATE + " DESC")?.use { c ->
                val ii = c.getColumnIndexOrThrow(Telephony.Sms._ID)
                val ai = c.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
                val bi = c.getColumnIndexOrThrow(Telephony.Sms.BODY)
                while (c.moveToNext()) {
                    val address = c.getString(ai).orEmpty()
                    if (c.getLong(ii) !in trashedIds && address.isNotBlank() && !map.containsKey(address)) {
                        map[address] = c.getString(bi).orEmpty()
                    }
                }
            }
        } catch (_: SecurityException) {
            Toast.makeText(this, "SMS access is not available.", Toast.LENGTH_LONG).show()
        }
        return map.map { (address, preview) ->
            Triple(address, names[numberKey(address)] ?: address, preview)
        }
    }
    private fun loadMessages(address: String): List<MessageRow> {
        val out = mutableListOf<MessageRow>()
        val trashedIds = trashMap().keys
        try {
            contentResolver.query(Telephony.Sms.CONTENT_URI,
                arrayOf(Telephony.Sms._ID, Telephony.Sms.BODY, Telephony.Sms.DATE, Telephony.Sms.TYPE,
                    Telephony.Sms.STATUS, Telephony.Sms.READ),
                "${Telephony.Sms.ADDRESS}=?", arrayOf(address), Telephony.Sms.DATE + " ASC")?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val inTrash = id in trashedIds
                    if (inTrash == showTrash) {
                        out.add(MessageRow(id, c.getString(1).orEmpty(), c.getLong(2), c.getInt(3), c.getInt(4), c.getInt(5)))
                    }
                }
            }
        } catch (_: SecurityException) {
            Toast.makeText(this, "SMS access is not available.", Toast.LENGTH_LONG).show()
        }
        return out
    }

    private fun unreadCount(): Int {
        val trashed = trashMap().keys
        var count = 0
        try {
            contentResolver.query(Telephony.Sms.CONTENT_URI,
                arrayOf(Telephony.Sms._ID), "${Telephony.Sms.READ}=0", null, null)?.use { cur ->
                while (cur.moveToNext()) if (cur.getLong(0) !in trashed) count++
            }
        } catch (_: Exception) { }
        return count
    }

    private fun markThreadRead(address: String) {
        val trashed = trashMap().keys
        val ids = mutableListOf<Long>()
        try {
            contentResolver.query(Telephony.Sms.CONTENT_URI,
                arrayOf(Telephony.Sms._ID), "${Telephony.Sms.ADDRESS}=? AND ${Telephony.Sms.READ}=0",
                arrayOf(address), null)?.use { cur ->
                while (cur.moveToNext()) {
                    val id = cur.getLong(0)
                    if (id !in trashed) ids.add(id)
                }
            }
            ids.chunked(400).forEach { batch ->
                val marks = batch.joinToString(",") { "?" }
                val values = ContentValues().apply { put(Telephony.Sms.READ, 1) }
                contentResolver.update(Telephony.Sms.CONTENT_URI, values,
                    "${Telephony.Sms._ID} IN ($marks)", batch.map { it.toString() }.toTypedArray())
            }
        } catch (_: Exception) {
            Toast.makeText(this, "Android did not allow this app to mark the thread as read. The default SMS role may be required.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun messageStatus(message: MessageRow): String = when (message.type) {
        Telephony.Sms.MESSAGE_TYPE_FAILED -> "Failed · hold for retry"
        Telephony.Sms.MESSAGE_TYPE_OUTBOX -> "Sending…"
        Telephony.Sms.MESSAGE_TYPE_SENT -> when (
            getSharedPreferences("callpilot_messages", MODE_PRIVATE)
                .getString("delivery_status_${message.id}", null)
        ) {
            "delivered" -> "Delivered"
            "failed" -> "Delivery failed"
            "pending" -> "Sent · awaiting delivery"
            else -> if (message.status == Telephony.Sms.STATUS_FAILED) "Send failed" else "Sent"
        }
        else -> if (message.read == 0) "Unread · Received" else "Received"
    }

    private fun showMessageActions(message: MessageRow) {
        val address = threadAddress ?: return
        val actions = mutableListOf("Copy message")
        if (message.type == Telephony.Sms.MESSAGE_TYPE_FAILED || message.status == Telephony.Sms.STATUS_FAILED) actions.add("Retry")
        actions.add("Delete permanently")
        AlertDialog.Builder(this).setItems(actions.toTypedArray()) { _, which ->
            when (actions[which]) {
                "Copy message" -> {
                    getSystemService(android.content.ClipboardManager::class.java)
                        .setPrimaryClip(android.content.ClipData.newPlainText("message", message.body))
                    Toast.makeText(this, "Message copied.", Toast.LENGTH_SHORT).show()
                }
                "Retry" -> compose(address, message.body)
                "Delete permanently" -> deleteSingleMessage(message.id)
            }
        }.show()
    }

    private fun deleteSingleMessage(id: Long) {
        if (!getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_SMS)) {
            Toast.makeText(this, "Permanent deletion requires the default SMS role, which is withheld until full MMS support is implemented.", Toast.LENGTH_LONG).show()
            return
        }
        AlertDialog.Builder(this).setTitle("Delete this message?")
            .setMessage("This deletes only this exact message record.")
            .setNegativeButton("Cancel", null).setPositiveButton("Delete") { _, _ ->
                try {
                    val deleted = contentResolver.delete(Telephony.Sms.CONTENT_URI,
                        "${Telephony.Sms._ID}=?", arrayOf(id.toString()))
                    val map = trashMap()
                    map.remove(id)
                    saveTrash(map)
                    if (deleted > 0) Toast.makeText(this, "Message deleted.", Toast.LENGTH_SHORT).show()
                    render()
                } catch (e: Exception) {
                    Toast.makeText(this, "Message could not be deleted: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }.show()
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
        if (requestCode == REQUEST_READ_SMS) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), 703)
                } else {
                    threadAddress = intent.getStringExtra("address")
                        ?: intent.data?.schemeSpecificPart?.substringBefore("?")
                    render()
                }
            }
            else {
                Toast.makeText(this, "Allow SMS access to view the CallPilot inbox. Your default Messages app still receives MMS.", Toast.LENGTH_LONG).show()
                finish()
            }
            return
        }
        if (requestCode == 703) {
            threadAddress = intent.getStringExtra("address")
                ?: intent.data?.schemeSpecificPart?.substringBefore("?")
            if (grantResults.firstOrNull() != PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "Contact names and contact search need Contacts permission. Number and message search remain available.", Toast.LENGTH_LONG).show()
            }
            render()
            return
        }
        if (requestCode == 93) {
            val dest = pendingDestination; val body = pendingBody; val dialog = pendingDialog
            pendingDestination = null; pendingBody = null; pendingDialog = null
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED && dest != null && body != null && dialog != null)
                chooseSubscriptionAndSend(dest, body, dialog)
            else Toast.makeText(this, "SIM selection permission was not granted. Choose the default SMS SIM in Android settings.", Toast.LENGTH_LONG).show()
        }
    }

    private fun sendMessage(dest: String, text: String, subscriptionId: Int, dialog: android.app.AlertDialog) {
        var messageId = -1L
        try {
            val manager = if (android.os.Build.VERSION.SDK_INT >= 31 && subscriptionId >= 0)
                getSystemService(SmsManager::class.java).createForSubscriptionId(subscriptionId)
            else if (subscriptionId >= 0) SmsManager.getSmsManagerForSubscriptionId(subscriptionId)
            else SmsManager.getDefault()
            val parts = manager.divideMessage(text)
            val now = System.currentTimeMillis()
            val values = ContentValues().apply {
                put(Telephony.Sms.ADDRESS, dest)
                put(Telephony.Sms.BODY, text)
                put(Telephony.Sms.DATE, now)
                put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_OUTBOX)
                put(Telephony.Sms.STATUS, Telephony.Sms.STATUS_PENDING)
                put(Telephony.Sms.READ, 1)
            }
            val rowUri = try { contentResolver.insert(Telephony.Sms.Outbox.CONTENT_URI, values) } catch (_: Exception) { null }
            messageId = rowUri?.lastPathSegment?.toLongOrNull() ?: -1L
            val sentIntents = ArrayList<android.app.PendingIntent>()
            val deliveryIntents = ArrayList<android.app.PendingIntent>()
            val messageKey = "$now-$messageId"
            for (part in parts.indices) {
                val callbackKey = "$messageKey-$part"
                val sent = Intent(this, ActionReceiver::class.java).setAction("SMS_SENT")
                    .setData(android.net.Uri.parse("callpilot://sms-callback/$callbackKey/sent"))
                    .putExtra("number", dest).putExtra("message_id", messageId)
                    .putExtra("message_key", messageKey).putExtra("part_index", part).putExtra("part_count", parts.size)
                    .putExtra("message_body", text).putExtra("sent_at", now)
                val delivered = Intent(this, ActionReceiver::class.java).setAction("SMS_DELIVERED")
                    .setData(android.net.Uri.parse("callpilot://sms-callback/$callbackKey/delivered"))
                    .putExtra("number", dest).putExtra("message_id", messageId)
                    .putExtra("message_key", messageKey).putExtra("part_index", part).putExtra("part_count", parts.size)
                sentIntents.add(android.app.PendingIntent.getBroadcast(this, 0, sent,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE))
                deliveryIntents.add(android.app.PendingIntent.getBroadcast(this, 0, delivered,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_MUTABLE))
            }
            if (parts.size > 1) manager.sendMultipartTextMessage(dest, null, parts, sentIntents, deliveryIntents)
            else manager.sendTextMessage(dest, null, text, sentIntents.firstOrNull(), deliveryIntents.firstOrNull())

            // If Android does not allow a non-default SMS app to create an Outbox row,
            // retain the legacy best-effort Sent entry. Delivery callbacks still report in logs.
            if (messageId <= 0L) {
                val sentValues = ContentValues(values).apply {
                    put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_SENT)
                    put(Telephony.Sms.STATUS, Telephony.Sms.STATUS_NONE)
                }
                try { contentResolver.insert(Telephony.Sms.Sent.CONTENT_URI, sentValues) } catch (_: Exception) { }
            }
            draftSendSucceeded = true
            getSharedPreferences("callpilot_messages", MODE_PRIVATE).edit()
                .remove(draftOriginKey).remove(activeDraftKey).apply()
            dialog.dismiss()
            threadAddress = dest
            render()
        } catch (e: Exception) {
            if (messageId > 0L) {
                try {
                    val failed = ContentValues().apply {
                        put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_FAILED)
                        put(Telephony.Sms.STATUS, Telephony.Sms.STATUS_FAILED)
                    }
                    contentResolver.update(Telephony.Sms.CONTENT_URI, failed,
                        "${Telephony.Sms._ID}=?", arrayOf(messageId.toString()))
                } catch (_: Exception) { }
            }
            Toast.makeText(this, "Message could not be sent: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun compose(address: String? = null, initialBody: String? = null) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        val to = EditText(this).apply { hint = "Phone number"; setSingleLine(true); setText(address.orEmpty()) }
        val body = EditText(this).apply { hint = "Write a message"; minLines = 3; gravity = Gravity.TOP }
        activeDraftKey = "draft_" + numberKeyForSearch(address.orEmpty()).ifBlank { "new" }
        draftOriginKey = activeDraftKey
        draftSendSucceeded = false
        val prefs = getSharedPreferences("callpilot_messages", MODE_PRIVATE)
        body.setText(initialBody ?: prefs.getString(activeDraftKey, "").orEmpty())
        if (initialBody != null) prefs.edit().putString(activeDraftKey, initialBody).apply()
        // Do not save partial recipient keys or load prefix drafts while the user types.
        // Save once on dismiss under the final recipient.
        to.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                activeDraftKey = "draft_" + numberKeyForSearch(s?.toString().orEmpty()).ifBlank { "new" }
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        box.addView(to)
        box.addView(body)
        AlertDialog.Builder(this).setTitle("New message").setView(box)
            .setNegativeButton("Cancel", null).setPositiveButton("Send", null).show().also { dialog ->
                dialog.setOnDismissListener {
                    val editor = prefs.edit()
                    if (draftSendSucceeded) {
                        editor.remove(draftOriginKey).remove(activeDraftKey)
                    } else {
                        editor.putString(activeDraftKey, body.text.toString())
                        if (draftOriginKey != activeDraftKey) editor.remove(draftOriginKey)
                    }
                    editor.apply()
                }
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val dest = to.text.toString().trim()
                    val message = body.text.toString()
                    if (dest.isBlank() || message.isBlank()) {
                        Toast.makeText(this, "Enter a number and message.", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
                        pendingDestination = dest
                        pendingBody = message
                        pendingDialog = dialog
                        requestPermissions(arrayOf(Manifest.permission.READ_PHONE_STATE), 93)
                    } else chooseSubscriptionAndSend(dest, message, dialog)
                }
            }
    }

    override fun onDestroy() {
        undoRunnable?.let { undoHandler.removeCallbacks(it) }
        undoRunnable = null
        undoBar = null
        super.onDestroy()
    }

}
