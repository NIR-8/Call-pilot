package com.pickup.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.provider.ContactsContract
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import java.util.Locale

/** Multi-select picker for the VIP and coworker lists. */
object PeoplePicker {
    private data class Person(val number: String, val name: String) { val key: String get() = Store.key(number) }

    /** needPermission is called when Contacts permission is missing and should be requested by the caller. */
    fun show(a: Activity, isVip: Boolean, skipPermissionRequest: Boolean, needPermission: () -> Unit) {
        val d = a.resources.displayMetrics.density
        fun dp(v: Int) = (v * d + 0.5f).toInt()
        val cText = Color.parseColor("#1C1C1E"); val cMuted = Color.parseColor("#8E8E93")
        fun box() = GradientDrawable().apply { setColor(Color.parseColor("#F8FAFA")); cornerRadius = dp(10).toFloat(); setStroke(dp(1), Color.parseColor("#E5E5EA")) }
        val title = if (isVip) "VIP callers" else "Coworkers"
        val saved = if (isVip) Store.vips(a) else Store.coworkers(a)
        val people = linkedMapOf<String, Person>()
        saved.forEach { (number, name) -> val p = Person(number, name); if (p.key.isNotBlank()) people[p.key] = p }
        if (a.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
            try {
                a.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
                    null, null, "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} COLLATE NOCASE ASC")?.use { cur ->
                    while (cur.moveToNext()) {
                        val p = Person(cur.getString(1).orEmpty().trim(), cur.getString(0).orEmpty().ifBlank { "Contact" })
                        if (p.key.isNotBlank() && !people.containsKey(p.key)) people[p.key] = p
                    }
                }
            } catch (_: Exception) { Toast.makeText(a, "Could not read contacts. Check Contacts permission.", Toast.LENGTH_LONG).show() }
        } else if (!skipPermissionRequest) { needPermission(); return }
        val all = people.values.sortedBy { it.name.lowercase(Locale.ROOT) }
        val selected = saved.map { Store.key(it.first) }.filter { it.isNotBlank() }.toMutableSet()
        var filter = 0
        val panel = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(8), dp(14), dp(8)) }
        val search = EditText(a).apply { hint = "Search by contact name or number"; setSingleLine(true); setPadding(dp(12), dp(8), dp(12), dp(8)); background = box() }
        panel.addView(search, LinearLayout.LayoutParams(-1, dp(48)).apply { bottomMargin = dp(7) })
        val filters = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        val bulk = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        val count = TextView(a).apply { textSize = 12f; setTextColor(cMuted) }
        val list = ListView(a)
        val visible = mutableListOf<Person>()
        fun label() { count.text = "${selected.size} selected  -  ${visible.size} shown  -  ${all.size} contacts" }
        lateinit var adapter: BaseAdapter
        fun refreshRows() {
            val q = search.text.toString().trim().lowercase(Locale.ROOT)
            visible.clear()
            visible.addAll(all.filter { p ->
                (q.isBlank() || p.name.lowercase(Locale.ROOT).contains(q) || p.number.contains(q)) &&
                    when (filter) { 1 -> p.key in selected; 2 -> p.key !in selected; else -> true }
            })
            label(); adapter.notifyDataSetChanged()
        }
        adapter = object : BaseAdapter() {
            override fun getCount() = visible.size
            override fun getItem(i: Int) = visible[i]
            override fun getItemId(i: Int) = visible[i].key.hashCode().toLong()
            override fun getView(i: Int, v: View?, parent: ViewGroup): View {
                val p = visible[i]
                val row = (v as? LinearLayout) ?: LinearLayout(a).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(5), dp(8), dp(5), dp(8))
                    addView(LinearLayout(a).apply {
                        orientation = LinearLayout.VERTICAL
                        addView(TextView(a).apply { id = android.R.id.text1; textSize = 14f; setTextColor(cText) })
                        addView(TextView(a).apply { id = android.R.id.text2; textSize = 12f; setTextColor(cMuted) })
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(CheckBox(a).apply { id = android.R.id.checkbox })
                }
                row.findViewById<TextView>(android.R.id.text1).text = p.name
                row.findViewById<TextView>(android.R.id.text2).text = p.number
                val check = row.findViewById<CheckBox>(android.R.id.checkbox)
                check.setOnCheckedChangeListener(null); check.isChecked = p.key in selected
                check.setOnCheckedChangeListener { _, on -> if (on) selected.add(p.key) else selected.remove(p.key); label() }
                row.setOnClickListener { check.isChecked = !check.isChecked }
                return row
            }
        }
        list.adapter = adapter
        fun chip(host: LinearLayout, t: String, act: () -> Unit) {
            host.addView(Button(a).apply { text = t; isAllCaps = false; textSize = 11f; setPadding(dp(5), 0, dp(5), 0); setOnClickListener { act() } },
                LinearLayout.LayoutParams(0, dp(40), 1f).apply { setMargins(dp(2), 0, dp(2), 0) })
        }
        chip(filters, "All") { filter = 0; refreshRows() }
        chip(filters, "Selected") { filter = 1; refreshRows() }
        chip(filters, "Not selected") { filter = 2; refreshRows() }
        chip(bulk, "Select shown") { visible.forEach { selected.add(it.key) }; refreshRows() }
        chip(bulk, "Clear shown") { visible.forEach { selected.remove(it.key) }; refreshRows() }
        panel.addView(filters); panel.addView(count); panel.addView(bulk)
        panel.addView(list, LinearLayout.LayoutParams(-1, dp(370)))
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) { refreshRows() }
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, af: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
        })
        refreshRows()
        val dialog = AlertDialog.Builder(a).setTitle("$title - select multiple").setView(panel)
            .setPositiveButton("Save", null).setNegativeButton("Cancel", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val chosen = all.filter { it.key in selected }
                if (isVip) { saved.forEach { Store.removeVip(a, Store.key(it.first)) }; chosen.forEach { Store.addVip(a, it.number, it.name) } }
                else { saved.forEach { Store.removeCoworker(a, Store.key(it.first)) }; chosen.forEach { Store.addCoworker(a, it.number, it.name) } }
                Toast.makeText(a, "${chosen.size} saved in ${if (isVip) "VIPs" else "Coworkers"}", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        }
        dialog.show()
    }
}
